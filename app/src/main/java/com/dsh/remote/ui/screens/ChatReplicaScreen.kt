package com.dsh.remote.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.MainBg
import com.dsh.remote.ui.screens.chat.SidebarBg
import com.dsh.remote.ui.screens.chat.BotAvatarModule
import com.dsh.remote.ui.screens.chat.BotAvatarSizeState
import com.dsh.remote.ui.screens.chat.chatContentTopPadding
import com.dsh.remote.ui.screens.chat.ChatTopFadeHeightDp
import com.dsh.remote.ui.screens.chat.chatBottomContentPaddingPx
import com.dsh.remote.ui.screens.chat.activityText
import com.dsh.remote.ui.screens.chat.avatarSignals
import com.dsh.remote.ui.screens.chat.speakerBotOrNull
import com.dsh.remote.ui.screens.chat.speakerMember
import com.dsh.remote.ui.screens.chat.resolveGroupAvatars
import com.dsh.remote.ui.screens.chat.effectiveAvatarPrefs
import com.dsh.remote.ui.screens.chat.rememberBotAvatarPrefsState
import com.dsh.remote.ui.screens.chat.toAvatarConfig
import com.dsh.remote.ui.screens.chat.ChatJumpArrowGapDp
import com.dsh.remote.ui.screens.chat.ChatJumpToLatestButton
import com.dsh.remote.ui.screens.chat.chatJumpArrowBottomPx
import com.dsh.remote.ui.screens.chat.ChatMode
import com.dsh.remote.ui.screens.chat.ChatReplicaActions
import com.dsh.remote.ui.screens.chat.ChatReplicaDataSource
import com.dsh.remote.ui.screens.chat.ChatReplicaUiState
import com.dsh.remote.ui.screens.chat.ReplicaFolder
import com.dsh.remote.ui.screens.chat.ReplicaInputBar
import com.dsh.remote.ui.screens.chat.ReplicaLeftSidebar
import com.dsh.remote.ui.screens.chat.ReplicaMessage
import com.dsh.remote.ui.screens.chat.ReplicaMessageList
import com.dsh.remote.ui.screens.chat.ReplicaRightSidebar
import com.dsh.remote.ui.screens.chat.ReplicaSession
import com.dsh.remote.ui.screens.chat.ReplicaTopBar
import com.dsh.remote.ui.screens.chat.TextWhite
import com.dsh.remote.ui.screens.chat.initialMessages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 复刻截图的聊天界面 — 按 dsh-remote-app 现有栈写的 Compose 版。
 *
 * 位置：dsh-remote-app/app/src/main/java/com/dsh/remote/ui/screens/ChatReplicaScreen.kt
 * 依赖：只有 Jetpack Compose + Material3 Icons，项目已有，无需加依赖。
 * 导航：composable("chat_replica") { ChatReplicaScreen() }
 * 头像：把头像图放进 res/drawable/avatar_doubao.png 后，
 *   把 Avatar 里的 Box 换成 Image(painterResource(R.drawable.avatar_doubao))。
 * 注意：不要底部 5 个按钮导航栏，本文件不含 BottomNavigation。
 * 顶栏/底栏：头像 + “豆包”胶囊 + “邀请”胶囊 + 汉堡按钮、输入胶囊都是悬浮的，
 *   直接叠在消息列表上面，本身没有任何黑色背板遮挡。
 * 键盘：点输入框弹键盘时页面内容跟随键盘上移（微信式丝滑跟随），
 *   主页面加 imePadding()（Compose 1.7 无 navigationBarsWithImePadding/union，用 imePadding+导航栏内边距组合），
 *   键盘高度逐帧同步，输入胶囊始终贴在键盘上方。
 * 会话栏滚动：进入/切换会话一律瞬时落在最新内容（列表状态按 currentSessionId 重建，
 *   不继承上一会话的像素位置），上滑离开底部时输入栏正上方浮出「回到底部」箭头
 *   （chat/ChatJumpToBottom.kt），点击柔和滚回最新内容并补齐长回复撑出视口的溢出像素。
 * 侧边栏：点左上角两条杠，侧边栏占屏幕 82%（参考 DSH 项目实测），
 *   主页面被整体向右推开，右侧露出约 18%，主页面左上/左下角是
 *   28dp 圆角 + 阴影，像一张卡片被推开一样，点右侧主页面可收起。
 *   左右滑动跟手 + 惯性：手指拖动主页面实时跟随，松手按速度
 *   （>400px/s）和拖过一半的距离惯性打开/收起，否则弹回。
 *
 * 文件结构（对标 remote 的 ui/ 分层，ui/md/ 子包的写法，2026-11-16 09:15 已修）：
 * 本文件只留入口编排：状态 + 手势 + 偏移/圆角计算 + 四块拼装。
 * 叶子 UI 全在 ui/screens/chat/ 子包：
 * - ChatReplicaContracts.kt：接口声明（目标契约，本地已接线，见 INTERFACE.md 第 4 节）
 * - ChatReplicaTheme.kt：颜色（浅色模式 #F5F6F7，名字沿用旧的 BgBlack/TextWhite）+
 *   ReplicaMessage(text, isUser, card) + ReplicaCard + initialMessages
 * - TopBar.kt：悬浮顶栏（头像 / 豆包胶囊 / 更多）
 * - MessageList.kt：消息列表（浅色气泡 + 富媒体卡片，含 IP 蓝色下划线）
 * - InputBar.kt：悬浮底部输入胶囊
 * - ChatJumpToBottom.kt：「回到底部」悬浮箭头 + 贴底容差口径 + 箭头偏移纯函数
 * - LeftSidebar.kt：左侧边栏（模式切换 / 文件夹 / 账号胶囊 / 设置，背板已移除）
 * - RightSidebar.kt：右侧边栏（轨迹时间线面板，无背板浮空）
 * 接口说明见根目录 INTERFACE.md（v3，含各模块实际签名与支持状态）。
 * 数据层不动：gateway/、net/、ssh/、store/ 一行没动；
 * 独立运行用本文件底部的 LocalChatReplicaDataSource（内存假实现）；
 * 接真实数据时把 dataSource 换成 GatewayChatReplicaDataSource，
 * 消息走 LiveSession 的 StateFlow，发送接到 DshRpc 即可。
 */

// ---- 完整入口：数据走 state，回调走 actions，消息走 dataSource ----
// 侧边栏显隐、跟手拖动、头像/名字展开是瞬态 UI 状态，由本函数内部持有；
// state 只带数据（消息初始值 / 输入 / 模式 / 账号 / 文件夹 / 轨迹）。
// onCloseSidebar 在这里同时收起左右栏并转发给 actions。
// messageContent：消息区插槽。默认渲染 dataSource 的 ReplicaMessageList（浅色假数据气泡，
// 独立运行用）；接 remote 时传 RemoteMessageList（ChatScreen 的行渲染，气泡/Markdown/工具卡
// 沿用 remote 的）。插槽自己管滚动跟随，入口只提供 listState。
// 拖动性能：位移走单一 sidebarOffsetPx 状态，只在 derivedStateOf / graphicsLayer / draw 阶段读取，
// 拖动与落位动画每帧只重绘不重组消息列表和侧边栏；侧边栏显隐用 derivedStateOf 只在开/合边界变化时重组。
// 圆角/上下留白/描边按拖动进度（|偏移|/侧边栏宽）插值，主页面随手指从屏幕边缘缓慢收缩，不跳变。
// 两次滑动规则：从左栏/右栏出发的一程只能回中间页，不能直达另一侧，想去另一侧必须回到中间页后再滑一次。
// v13（2026-12-14）：手势按主流 Drawer 交互规范重构 —— 系统 touchSlop（~8dp）判方向 + 30° 方向锁，
// 越 slop 重新记起点（阈值内位移不补发）并 1:1 跟手；松手按 400px/s 速度阈值 + 50% 位置阈值双条件落位；
// 落位改用临界阻尼弹簧并继承手指初速度，边界硬截断；子层横向滚动/文本框消费优先，纵向滚动先过 slop 即让行。
// v14（2026-12-14）：侧边栏改为永久常驻挂载（收起时移出屏幕外 + alpha=0，命中测试失效），
// 后台轮询/串流由 LocalSidebarPresence 的左右可见性控制启停；拖动期间全链路不把位移读进组合（0 重组）。
// v15（2026-12-15）：恢复侧边栏展开「由模糊变清晰」RenderEffect 渐变（带量化缓存，隐藏与到位释放离屏层）；
// 修复弹簧长尾巴与收起态锁死旧侧边界的问题，支持关闭一侧后零等待直接连续滑开另一侧。
@Composable
fun ChatReplicaScreen(
    state: ChatReplicaUiState,
    actions: ChatReplicaActions,
    dataSource: ChatReplicaDataSource,
    /** 顶部悬浮形象档位状态（无/小/中/大）；由 GatewayApp 创建并共享。 */
    sizeState: BotAvatarSizeState? = null,
    onMenuClick: () -> Unit = {},
    onInviteClick: () -> Unit = {},
    leftSidebarSettingsContent: (@Composable (onClose: () -> Unit) -> Unit)? = null,
    rightSidebarContent: (@Composable () -> Unit)? = null,
    /** BOT 模式右侧边栏专属背板配色：右侧栏展开时同步铺满整屏，避免主页面缩小后露出默认底色。 */
    rightSidebarBackdropTop: Color? = null,
    rightSidebarBackdropBottom: Color? = null,
    /** 左右侧栏实际显隐回报给上层，供加载态/已连接分支切换时恢复用户刚打开的页面。 */
    onLeftSidebarVisibilityChanged: (Boolean) -> Unit = {},
    onRightSidebarVisibilityChanged: (Boolean) -> Unit = {},
    /** 消息列表是否使用倒置布局（DSH 为 true；Codex / Antigravity 正向列表传 false，保证「回到底部」按钮方向正确）。 */
    reverseMessageLayout: Boolean = true,
    messageContent: @Composable (LazyListState, Dp) -> Unit = { listState, _ ->
        val messages by dataSource.messages.collectAsState()
        // 键盘展开/收起时不要用 animateScrollToItem 做动画滚动，
        // 动画滚动在窗口 resize 期间会掉帧，改成瞬间滚动
        LaunchedEffect(messages.size) {
            if (messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
        }
        ReplicaMessageList(
            messages = messages,
            listState = listState,
            // 顶部预留出 bot 形象卡的位置：BOT 模式多留一段形象高度，标准模式形象已移除只留顶栏
            modifier = Modifier
                .fillMaxSize()
                .padding(top = chatContentTopPadding(state.selectedMode == ChatMode.BOT))
        )
    }
) {
    // 侧边栏宽按屏幕宽算（根容器是 fillMaxSize，maxWidth 就是屏幕宽）：
    // 侧栏滑动手势挂在根容器上（全屏任意位置都能左右滑），根容器的 modifier 在
    // BoxWithConstraints 内容跑起来之前就定下来了，所以宽在这里先算好。
    // 右侧侧边栏和左侧一样宽：82%（90% 时主页面窄条比 48px 圆角还窄，圆角描边显不出来）
    val density = LocalDensity.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val hostView = LocalView.current
    val screenWidthPx = with(density) {
        LocalConfiguration.current.screenWidthDp.dp.toPx()
    }
    val systemMaxFlingVelocityPx = remember(context) {
        android.view.ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    }
    val maxFlingVelocityPx = remember(screenWidthPx, systemMaxFlingVelocityPx) {
        resolveSidebarMaxFlingVelocityPx(screenWidthPx, systemMaxFlingVelocityPx)
    }
    val sidebarWidthPx = screenWidthPx * 0.82f
    val rightSidebarWidthPx = sidebarWidthPx
    val fullscreenEnterThresholdPx = resolveSidebarFullscreenThresholdPx(sidebarWidthPx, screenWidthPx)
    val fullscreenExitHysteresisPx = sidebarWidthPx + (screenWidthPx - sidebarWidthPx) * 0.30f
    // 瞬态 UI 状态：初始值取 state，之后由本函数内部改
    var showSidebar by remember { mutableStateOf(state.showLeftSidebar) }
    var showRightSidebar by remember { mutableStateOf(state.showRightSidebar) }
    var isSidebarFullscreen by remember { mutableStateOf(false) }
    // 侧边栏当前位移（px）：唯一真值。拖动时每帧 1:1 跟随手指，松手后由弹簧动画直接写回。
    // 只读于 derivedStateOf / graphicsLayer / draw 阶段，拖动过程不触发内容重组。
    var sidebarOffsetPx by remember {
        mutableFloatStateOf(
            when {
                state.showLeftSidebar -> sidebarWidthPx
                state.showRightSidebar -> -rightSidebarWidthPx
                else -> 0f
            }
        )
    }
    var isDragging by remember { mutableStateOf(false) }
    var isSidebarAnimating by remember { mutableStateOf(false) }
    // 本次手势出发时的静止位：决定这一下能去哪 —— 从左栏/右栏出发只能回中间页，
    // 不能一次滑到另一侧；想去另一侧必须再滑一次（中间页 → 另一侧）
    var dragStartOffsetPx by remember { mutableFloatStateOf(0f) }
    // 从中间页起手时，按第一下位移方向锁死本次只能开哪一侧（标准抽屉行为：不能一划到底再反向穿到另一侧）
    var dragSideLock by remember { mutableIntStateOf(0) }
    // 本次手势是否允许拉入全屏：仅「侧边栏已展开后再次拖拽」允许，从中间页首次展开停在 82% 不误进全屏。
    var dragAllowFullscreen by remember { mutableStateOf(false) }
    // 本次拖拽是否已处于全屏触发区（带滞回防抖，保证进/退全屏各只震动一次）
    var dragInFullscreenZone by remember { mutableStateOf(false) }
    // 方向预挂载：0 无 / 1 左栏（右拖）/ -1 右栏（左拖）。
    // 只用于提前把侧栏组合出来、收键盘、冻结流式刷新，不参与位移计算。
    var swipeArmedSide by remember { mutableIntStateOf(0) }

    fun triggerFullscreenEnterHaptic() {
        val performed = hostView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        if (!performed) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    fun triggerFullscreenExitHaptic() {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    // 会话栏列表状态按会话重建：切会话绝不能继承上一会话的像素位置（否则进新会话先闪在旧位置，
    // 再被滚动动画拖到底），也不能留着旧的 layoutInfo 快照 —— 空会话的原生空态页上，
    // 残留的「不在底部」判定会让输入框上方凭空冒出一个「回到底部」箭头。
    // 每次进入会话都是全新状态（首帧在第 0 项），由 RemoteMessageList 的进会话贴底协程瞬时落到最新内容。
    val listState = remember(state.currentSessionId) { LazyListState() }
    // Bot 形象本地偏好（形象/配色/材质/体积），点击顶部形象卡可自定义
    val botAvatarPrefs = rememberBotAvatarPrefsState()
    // 键盘跟随（微信式，按用户方案重做）：主页面不再用 imePadding 缩整体——Box 收缩会让
    // 列表底部内容被截，且 imeNestedScroll 在 1.7.2 上推不动。改为：列表底部 padding =
    // 键盘/导航栏实时高度 + 输入框高度 + 16dp，键盘每帧高度增量用 dispatchRawDelta 同步
    // 推列表上移；停在历史消息中间也不会跳回底部（只推增量，不 scrollToItem）。
    // 注意：1.7.2 没有 navigationBarsWithImePadding()，底部内边距用 maxOf(ime, navigationBars)。
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var inputBarHeightPx by remember { mutableIntStateOf(0) }
    // 「主输入卡片」自身高度（不含队列/待办 dock 与斜杠菜单）：底部实色遮罩的兜底定位口径。
    var composerHeightPx by remember { mutableIntStateOf(0) }
    // 主输入卡片上边缘的实测位置（窗口坐标）与遮罩画布的窗口原点：
    // 遮罩只在「实测到卡片上沿」时才按它画，避免用「底距 + 卡片高」推算时把边界算进卡片内部
    // （实机上那会表现为遮罩从输入框中间开始、字还露在卡片上沿）。
    var composerTopInRootPx by remember { mutableFloatStateOf(-1f) }
    var veilOriginInRootPx by remember { mutableFloatStateOf(0f) }
    // 输入栏整摞高度（斜杠菜单 + 队列/待办 dock + 输入卡片），只用于把「回到底部」箭头
    // 摆到整个输入栏正上方：斜杠菜单弹出时输入卡片本身高度不变，但挡住箭头的区域变高了。
    var inputStackHeightPx by remember { mutableIntStateOf(0) }
    val imeInsets = WindowInsets.ime
    val navInsets = WindowInsets.navigationBars

    // 任意一侧侧边栏处于打开、拖动或落位动画中时，主会话页忽略键盘高度变化，避免侧边栏搜索框调起键盘时误抬升主页面与主输入框
    val sidebarActiveState = remember {
        derivedStateOf {
            showSidebar || showRightSidebar || isSidebarAnimating || sidebarOffsetPx.absoluteValue > 0.5f
        }
    }
    // 侧边栏处于手指跟手拖动或松手落位动画的短暂区间：冻结主聊天区与右侧轨迹面板的流式后台重组，保证满帧跟手。
    // 通过稳定对象 + snapshotFlow 更新，不把布尔值放进 CompositionLocal（否则拖动开始那一帧
    // 整棵消息列表会被迫重组，掉帧后手指位移堆积，表现为「滑一段后猛地一动」）。
    val sidebarMotion = remember { SidebarMovingState() }
    LaunchedEffect(sidebarMotion) {
        snapshotFlow { isDragging || isSidebarAnimating }.collect { sidebarMotion.moving = it }
    }
    // 左右侧边栏是否可见（含预挂载/拖动/落位动画）：用于常驻挂载时控制后台协程与串流
    val showLeftState = remember {
        derivedStateOf { showSidebar || swipeArmedSide > 0 || sidebarOffsetPx > 0.5f }
    }
    val showRightState = remember {
        derivedStateOf { showRightSidebar || swipeArmedSide < 0 || sidebarOffsetPx < -0.5f }
    }
    val sidebarPresence = remember(showLeftState, showRightState) {
        SidebarPresenceState(showLeftState, showRightState)
    }

    // 仅在侧边栏静止后把显隐同步给宿主，避免滑开/收起动画中途触发 GatewayApp 整屏重组掉帧
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(showSidebar, showRightSidebar, isDragging || isSidebarAnimating) }
            .collect { (left, right, busy) ->
                if (!busy) {
                    onLeftSidebarVisibilityChanged(left)
                    onRightSidebarVisibilityChanged(right)
                }
            }
    }

    // 打开侧边栏时自动收起主会话页键盘（键盘未弹出时不发无效 IPC，避免连续短滑卡顿）
    LaunchedEffect(showSidebar, showRightSidebar) {
        if ((showSidebar || showRightSidebar) && imeInsets.getBottom(density) > 0) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    // 底部内边距是高频状态（键盘 / 输入卡片展开期间每帧变化）。
    // 关键：不要让 ChatReplicaScreen 本体直接读它，否则每帧都会重组整屏（含巨大的左侧会话栏），
    // 表现为「会话多时展开输入框卡顿掉帧」。改为写一个独立 State，只在 MessageContentSlot 叶子节点里读取，
    // 把每帧重组范围收敛到消息列表本身；其余顶栏 / 侧栏 / Bot 形象完全不参与。
    val bottomContentPaddingState = remember {
        mutableStateOf(with(density) { navInsets.getBottom(density).toDp() } + 84.dp)
    }
    // 在 snapshotFlow 中读取 imeInsets，避免键盘动画期间每帧触发整个 ChatReplicaScreen 重组。
    // 关键修复：键盘/输入卡片展开时不再逐帧 dispatchRawDelta（那会在 260ms 动画里发 16+ 次
    // 命令式滚动，每次强制 LazyColumn 全量 relayout，并与消息列表自己的贴底协程抢 MutatorMutex）。
    // 现在只更新 contentPadding：LazyColumn 在贴底状态下会自动把末项顶上来，零命令式滚动。
    // 卡片区改为固定高度后，padding 直接跟随即可——不再需要「快增慢减」延迟（那会让正文卡在半空）。
    LaunchedEffect(density, listState) {
        snapshotFlow {
            chatBottomContentPaddingPx(
                imeBottomPx = imeInsets.getBottom(density),
                navigationBottomPx = navInsets.getBottom(density),
                inputBarHeightPx = inputBarHeightPx,
                barPaddingPx = with(density) { 16.dp.roundToPx() },
                ignoreIme = sidebarActiveState.value,
            )
        }.collect { totalPx: Int ->
            bottomContentPaddingState.value = with(density) { totalPx.toDp() }
        }
    }
    // 手势 lambda 只在首次组合挂上去（pointerInput key 不含 state），
    // 而 state 每次重组都是新快照：用 rememberUpdatedState 兜住，松手判定永远读最新一份
    val latestState = rememberUpdatedState(state)

    // 落位动画的唯一入口：取消上一次动画，从当前视觉位移起，用弹簧把惯性自然过渡到目标锚点。
    // 弹簧使用临界阻尼（不回弹震荡）+ 手指离开时的初速度；动画每帧只写 sidebarOffsetPx（绘制阶段读取），
    // 不触发内容重组。中途再上手会在 onSwipeStarted 里取消它并从当前位置接管。
    val scope = rememberCoroutineScope()
    var snapJob by remember { mutableStateOf<Job?>(null) }
    fun animateSidebarTo(
        targetPx: Float,
        initialVelocityPx: Float,
        minPx: Float,
        maxPx: Float,
        stiffness: Float,
    ) {
        snapJob?.cancel()
        val startPx = sidebarOffsetPx
        if (startPx == targetPx) {
            sidebarOffsetPx = targetPx
            snapJob = null
            isSidebarAnimating = false
            sidebarMotion.moving = isDragging
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // 使用与 Compose spring(DampingRatioNoBouncy, stiffness) 一致的临界阻尼解析解，
                // 但对单帧 dt 做 32ms 上限钳位：流畅帧下与原动画完全一致，
                // 连续短滑若首帧被主线程/GPU 卡住，也不会一口气跳到终点变成瞬时展开。
                var current = startPx
                var velocity = initialVelocityPx
                var lastFrameNanos = 0L
                val thresholdPx = 0.5f
                while (true) {
                    val frameNanos = withFrameNanos { it }
                    if (lastFrameNanos == 0L) {
                        lastFrameNanos = frameNanos
                        continue
                    }
                    val dtNanos = (frameNanos - lastFrameNanos).coerceIn(0L, SidebarMaxFrameStepNanos)
                    lastFrameNanos = frameNanos
                    if (dtNanos == 0L) continue
                    val dtSec = dtNanos / 1_000_000_000f
                    val step = stepCriticallyDampedSpring(
                        current = current,
                        velocity = velocity,
                        target = targetPx,
                        stiffness = stiffness,
                        dtSec = dtSec,
                        minPx = minPx,
                        maxPx = maxPx,
                        visibilityThreshold = thresholdPx,
                    )
                    current = step.value
                    velocity = step.velocity
                    sidebarOffsetPx = current
                    if (step.finished) break
                }
                sidebarOffsetPx = targetPx
            } finally {
                if (snapJob === coroutineContext[Job]) {
                    snapJob = null
                    isSidebarAnimating = false
                    sidebarMotion.moving = isDragging
                }
            }
        }
        snapJob = job
        isSidebarAnimating = true
        sidebarMotion.moving = true
        job.start()
    }

    /** 点击/程序触发的开合：允许从收起途中平滑跨过 0 到目标侧，不跳变。 */
    fun animateOffsetTo(targetPx: Float) {
        val startPx = sidebarOffsetPx
        if (targetPx.absoluteValue < screenWidthPx - 1f) {
            isSidebarFullscreen = false
        }
        val minPx = minOf(startPx, targetPx).coerceAtLeast(-screenWidthPx)
        val maxPx = maxOf(startPx, targetPx).coerceAtMost(screenWidthPx)
        // 顶部按钮展开与切换 BOT/会话后的收起共用同一弹簧参数与同一套圆角/调暗/缩放过渡
        animateSidebarTo(targetPx, 0f, minPx, maxPx, stiffness = SidebarToggleStiffness)
    }

    // 横竖屏切换 / 屏幕尺寸变化：仅在静止态把侧栏重新对齐到新的宽度（含全屏态），避免拖动或动画途中瞬移
    LaunchedEffect(screenWidthPx) {
        if (!isDragging && !isSidebarAnimating) {
            sidebarOffsetPx = resolveSidebarRealignOffsetPx(
                showLeft = showSidebar,
                showRight = showRightSidebar,
                isFullscreen = isSidebarFullscreen,
                sidebarWidthPx = sidebarWidthPx,
                rightSidebarWidthPx = rightSidebarWidthPx,
                screenWidthPx = screenWidthPx,
            )
        }
    }

    // 任意收起侧边栏操作（滑动关闭、点击右侧主页面、新建/切换会话等）均自动收起主机切换胶囊
    LaunchedEffect(showSidebar) {
        if (!showSidebar && state.accountPanelExpanded) {
            actions.onAccountCollapse()
        }
    }

    // 收起左右栏：先改本地显隐，再转发给 actions
    val closeSidebars: () -> Unit = {
        showSidebar = false
        showRightSidebar = false
        animateOffsetTo(0f)
        if (state.accountPanelExpanded) actions.onAccountCollapse()
        actions.onCloseSidebar()
    }

    // 系统返回键：侧边栏打开/拖动时优先收起侧边栏（LeftSidebar 内的设置/账号面板 BackHandler 后注册，优先处理）。
    // 用独立小组件读取状态，避免拖动边界变化时重组整个 ChatReplicaScreen。
    SidebarBackHandler(active = { sidebarActiveState.value }, onBack = closeSidebars)

    // ---- 跟手拖拽：1:1 位移 + 两段式全屏 + 两次滑动规则（关闭后可立即连续滑向另一侧） ----
    // 静止开着左栏/右栏时再次拖拽：可向内收起（不误穿另一侧），也可继续向外拉到 100% 全屏并给震动反馈；
    // 处于中间页或刚关闭一侧正在收起时起手：按新手指方向展开到常规 82%（不误进全屏），平滑穿过 0 无需等待。
    fun applySwipeDelta(deltaPx: Float) {
        if (deltaPx == 0f) return
        if (dragStartOffsetPx == 0f && dragSideLock == 0) {
            dragSideLock = if (deltaPx > 0f) 1 else -1
        }
        val side = when {
            dragStartOffsetPx > 0f -> 1
            dragStartOffsetPx < 0f -> -1
            else -> dragSideLock
        }
        val leftMaxPx = if (dragAllowFullscreen) screenWidthPx else sidebarWidthPx
        val rightMinPx = if (dragAllowFullscreen) -screenWidthPx else -rightSidebarWidthPx
        val (minPx, maxPx) = when {
            dragStartOffsetPx > 0f -> 0f to leftMaxPx
            dragStartOffsetPx < 0f -> rightMinPx to 0f
            side > 0 -> minOf(0f, sidebarOffsetPx) to leftMaxPx
            side < 0 -> rightMinPx to maxOf(0f, sidebarOffsetPx)
            else -> rightMinPx to leftMaxPx
        }
        val nextOffsetPx = (sidebarOffsetPx + deltaPx).coerceIn(minPx, maxPx)
        sidebarOffsetPx = nextOffsetPx
        if (dragAllowFullscreen) {
            val absOffset = nextOffsetPx.absoluteValue
            if (!dragInFullscreenZone && absOffset >= fullscreenEnterThresholdPx) {
                dragInFullscreenZone = true
                triggerFullscreenEnterHaptic()
            } else if (dragInFullscreenZone && absOffset <= fullscreenExitHysteresisPx) {
                dragInFullscreenZone = false
                triggerFullscreenExitHaptic()
            }
        }
    }

    // ---- 松手落位：速度阈值 400px/s（300–500 区间）+ 50%/全屏位置阈值，弹簧继承手指初速度（原始方案） ----
    fun finishSwipe(velocityPx: Float) {
        isDragging = false
        swipeArmedSide = 0
        val startPx = dragStartOffsetPx
        val currentPx = sidebarOffsetPx
        val allowFullscreen = dragAllowFullscreen
        val wasInFullscreenZone = dragInFullscreenZone
        val wasFullscreenBeforeDrag = isSidebarFullscreen
        val targetPx = resolveSidebarTargetPx(
            currentPx = currentPx,
            velocityPx = velocityPx,
            startPx = startPx,
            sideLock = dragSideLock,
            sidebarWidthPx = sidebarWidthPx,
            rightSidebarWidthPx = rightSidebarWidthPx,
            screenWidthPx = screenWidthPx,
            allowFullscreen = allowFullscreen,
        )
        val nextFullscreen = allowFullscreen &&
            (targetPx == screenWidthPx || targetPx == -screenWidthPx)
        if (nextFullscreen && !wasInFullscreenZone) {
            triggerFullscreenEnterHaptic()
        } else if (wasFullscreenBeforeDrag && !nextFullscreen && targetPx != 0f && wasInFullscreenZone) {
            triggerFullscreenExitHaptic()
        }
        val minPx = minOf(currentPx, targetPx).coerceAtLeast(-screenWidthPx)
        val maxPx = maxOf(currentPx, targetPx).coerceAtMost(screenWidthPx)
        showSidebar = targetPx > 0f
        showRightSidebar = targetPx < 0f
        isSidebarFullscreen = nextFullscreen
        dragAllowFullscreen = false
        dragInFullscreenZone = false
        if (!showSidebar && !showRightSidebar && startPx > 0f) {
            if (latestState.value.accountPanelExpanded) actions.onAccountCollapse()
            actions.onCloseSidebar()
        }
        animateSidebarTo(targetPx, velocityPx, minPx, maxPx, stiffness = SidebarFlingStiffness)
    }

    LaunchedEffect(state.openRightSidebarNonce) {
        if (state.openRightSidebarNonce > 0) {
            showSidebar = false
            showRightSidebar = true
            animateOffsetTo(-rightSidebarWidthPx)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                // 右侧栏（BOT 模式）展开或拖动期间，根背板同步换成该 BOT 的专属配色：
                // 主页面纵向缩小 / 圆角后露出的顶部、底部与左侧区域都由同一块背板铺满，不再露出默认主题底色。
                val totalOffset = sidebarOffsetPx
                val top = rightSidebarBackdropTop
                val bottom = rightSidebarBackdropBottom
                if (totalOffset < -0.5f && top != null && bottom != null) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(top, bottom),
                            startY = 0f,
                            endY = size.height,
                        ),
                    )
                } else {
                    drawRect(color = MainBg)
                }
            }
            // 左右滑动跟手 + 惯性：挂在根容器上，主页面任意位置都能左右滑开/收起侧边栏
            // （顶栏、输入框、侧栏空白区均可；横向滚动内容与可横滑组件优先消费，子层消费即放手；竖向滑动、点按不受影响）。
            // 手势规则对齐主流 Drawer：
            //  · 系统 touchSlop（约 8dp）判方向；横向位移必须明显占优（夹角 < 30°）才接管，否则本次让给列表滚动；
            //  · 越过 slop 时重新记起点（阈值内位移不补发），只跟当前帧增量，首帧不跳变；
            //  · 松手：速度 > 400px/s 甩到方向上的下一个锚点，否则按 50% 位置阈值吸附最近锚点；
            //  · 落位用临界阻尼弹簧继承手指初速度，无回弹震荡；
            //  · 滑到头硬截断；主页面横向滚动组件优先消费（子层消费即放手）；
            //  · 从左/右栏起手只能回本侧或中间页，想去另一侧必须回中间页后再滑一次。
            .sidebarSwipeGesture(
                // 屏幕宽/旋转变化时重启手势，避免闭包抓到旧宽度
                key = sidebarWidthPx to screenWidthPx,
                maxFlingVelocityPx = maxFlingVelocityPx,
                // 方向预挂载：先把这一侧的侧栏挂上，并冻结流式刷新和键盘，
                // 把首次挂载整棵侧栏的开销落在页面静止的帧里
                onSwipeArmed = { direction ->
                    // 同步置位 moving，避免子侧栏 presence 先翻转而异步 snapshotFlow 尚未跟上
                    sidebarMotion.moving = true
                    // 中间页或刚触发关闭正在收起时，允许立刻按新方向预激活目标侧
                    if (!showSidebar && !showRightSidebar) {
                        swipeArmedSide = direction
                    }
                    if (!isDragging) {
                        isDragging = true
                        // 键盘没开就别走一遍 IME 收起：收起键盘会触发窗口 resize + 列表重排
                        if (imeInsets.getBottom(density) > 0) {
                            focusManager.clearFocus(force = true)
                            keyboardController?.hide()
                        }
                    }
                },
                // 越过 slop、正式接管：取消落位动画，从当前视觉位置无缝接管。
                // 若此时侧边栏已处于关闭目标（含收起动画尾巴），视为全新从中间页起手，按新手指方向直开目标侧。
                onSwipeStarted = { direction ->
                    snapJob?.cancel()
                    snapJob = null
                    isSidebarAnimating = false
                    isDragging = true
                    sidebarMotion.moving = true
                    val session = resolveSwipeStartState(
                        showLeft = showSidebar,
                        showRight = showRightSidebar,
                        currentOffsetPx = sidebarOffsetPx,
                        swipeDirection = direction,
                    )
                    dragStartOffsetPx = session.startOffsetPx
                    dragSideLock = session.sideLock
                    dragAllowFullscreen = session.allowFullscreen
                    dragInFullscreenZone = session.allowFullscreen &&
                        sidebarOffsetPx.absoluteValue >= fullscreenEnterThresholdPx
                },
                onSwipeDelta = { deltaPx -> applySwipeDelta(deltaPx) },
                onSwipeFinished = { velocityPx, wasSwiping ->
                    if (wasSwiping) {
                        finishSwipe(velocityPx)
                    } else {
                        isDragging = false
                        sidebarMotion.moving = isSidebarAnimating
                        swipeArmedSide = 0
                        dragAllowFullscreen = false
                        dragInFullscreenZone = false
                    }
                },
            )
    ) {
        // 顶栏纵向位移用的像素常量（组合阶段算一次，不随拖动变）：上下留白 12dp
        val gapPx = with(density) { 12.dp.toPx() }
        // 侧边栏只渲染当前要显示的那一个：两边都是 82% 宽、背景透明，
        // 同时渲染会在中间 18%~82% 区域互相透出，顶部图例/底部状态行叠成乱码。
        // 显隐看总偏移，不只看显隐布尔：收起时布尔一翻、静止位才刚开始从 ±82% 滑回 0，
        // 如果这时就卸载侧边栏，主页面还没滑回来盖住它，侧边栏先没了、底下露黑底；
        // 所以只要页面还偏着（总偏移 > 0.5px），对应侧的侧边栏就一直留着，
        // 偏移回到 0（主页面完全盖住）那一刻才卸载。
        // 侧边栏常驻挂载（不再按显隐销毁/重建 UI 节点）：隐藏时只停后台任务、不绘制、不占触摸。
        // 用 snapshotFlow 监听显隐（不把布尔值读进组合），拖动/动画中触发 0 次重组。
        LaunchedEffect(showLeftState) {
            snapshotFlow { showLeftState.value }.collect { visible ->
                if (!visible && latestState.value.leftSidebarSettingsOpen) {
                    actions.onCloseSettings()
                }
            }
        }
        // 点主页面收起的遮罩：展开中或拖动中才有，只在偏移过 0 的边界变化时重组
        // （独立小组件读取可见性，避免主页面内容作用域跟着重组）
        val pageCornerRadiusPx = with(density) { 40.dp.toPx() }
        val pageDimMaxAlpha = 0.34f
        val borderStrokePx = with(density) { 2.dp.toPx() }
        val verticalShrinkPx = with(density) { 24.dp.toPx() }
        // 侧栏「从屏幕内向外推出」的起始压深：展开初段先向屏幕内侧压 28dp，到位归 0
        val revealDepthShiftPx = with(density) { 28.dp.toPx() }
        // 侧栏「由模糊变清晰」的最大模糊半径：控制在 10dp 以降低首帧离屏高斯模糊开销
        val revealMaxBlurPx = with(density) { 10.dp.toPx() }
        val leftRevealBlurCache = remember { SidebarBlurCache() }
        val rightRevealBlurCache = remember { SidebarBlurCache() }

        // 侧栏展开进度：0 = 完全收起（整层被主页面盖住），1 = 完全展开。
        // 只在 graphicsLayer / draw 的 lambda 里读：拖动中每帧只更新绘制参数，不触发任何内容重组。
        // 左右侧栏必须按位移符号分别计算，避免常驻双侧挂载时打开一侧把另一侧也一起画出来。
        fun leftSidebarRevealFraction(): Float =
            resolveSidebarRevealFraction(sidebarOffsetPx, sidebarWidthPx, isRightSide = false)
        fun rightSidebarRevealFraction(): Float =
            resolveSidebarRevealFraction(sidebarOffsetPx, rightSidebarWidthPx, isRightSide = true)
        fun leftSidebarFullscreenFraction(): Float =
            resolveSidebarFullscreenFraction(sidebarOffsetPx, sidebarWidthPx, screenWidthPx, isRightSide = false)
        fun rightSidebarFullscreenFraction(): Float =
            resolveSidebarFullscreenFraction(sidebarOffsetPx, rightSidebarWidthPx, screenWidthPx, isRightSide = true)

        // ---- 左侧边栏（在主页面下层，常驻挂载；隐藏时跳过绘制、后台任务由 presence 控制；二次右拖可撑满全屏） ----
        ReplicaLeftSidebar(
                modifier = Modifier
                    .sidebarDynamicWidth(
                        baseFraction = 0.82f,
                        expandProgress = { leftSidebarFullscreenFraction() },
                    )
                    .sidebarRevealLayer(
                        isRightSide = false,
                        reveal = { leftSidebarRevealFraction() },
                        depthShiftPx = revealDepthShiftPx,
                        maxBlurPx = revealMaxBlurPx,
                        blurCache = leftRevealBlurCache,
                    )
                    .background(SidebarBg)
                    .statusBarsPadding(),
                selectedMode = state.selectedMode,
                onModeToggle = { actions.onModeToggle() },
                onSelectMode = { actions.onSelectMode(it) },
                sessionListLoading = state.sessionListLoading,
                botModeState = state.botModeState,
                botModeLoading = state.botModeLoading,
                botModeError = state.botModeError,
                botPluginInstall = state.botPluginInstall,
                activeBotId = state.activeBotId,
                activeRoomId = state.activeRoomId,
                botModelCatalog = state.botModelCatalog,
                botAvatarCatalog = state.botAvatarCatalog,
                botAvatarSyncing = state.botAvatarSyncing,
                onSelectBot = { botId ->
                    actions.onSelectBot(botId)
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                onSaveBot = { botId, draft ->
                    actions.onSaveBot(botId, draft)
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                onSaveBotAvatar = { botId, avatar -> actions.onSaveBotAvatar(botId, avatar) },
                onRandomizeBotAvatar = { botId -> actions.onRandomizeBotAvatar(botId) },
                onDeleteBot = { actions.onDeleteBot(it) },
                onStopBot = { actions.onStopBot(it) },
                onArchiveBotChat = { actions.onArchiveBotChat(it) },
                onDeleteBotChat = { actions.onDeleteBotChat(it) },
                onRefreshBotMode = { actions.onRefreshBotMode() },
                onInstallBotPlugin = { actions.onInstallBotPlugin() },
                onUpdateBotPlugin = { actions.onUpdateBotPlugin() },
                onSelectRoom = { roomId ->
                    actions.onSelectRoom(roomId)
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                onSaveRoom = { roomId, draft ->
                    actions.onSaveRoom(roomId, draft)
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                onDeleteRoom = { actions.onDeleteRoom(it) },
                onNewSession = {
                    actions.onNewSession()
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                onCloseSidebar = closeSidebars,
                folders = state.folders,
                currentSessionId = state.currentSessionId,
                switchingSessionId = state.switchingSessionId,
                onFolderToggle = { actions.onFolderToggle(it) },
                accountPanelExpanded = state.accountPanelExpanded,
                onAccountToggle = { actions.onAccountToggle() },
                onAccountCollapse = { actions.onAccountCollapse() },
                accounts = state.accounts,
                selectedAccount = state.selectedAccount,
                accountAvatarUrl = state.accountAvatarUrl,
                accountDisplayName = state.accountDisplayName,
                accountSignedIn = state.accountSignedIn,
                onAccountSelect = { actions.onAccountSelect(it) },
                onAccountEdit = { actions.onAccountEdit(it) },
                onAccountLogin = { actions.onAccountLogin() },
                onAccountSignOut = { actions.onAccountSignOut() },
                onAddConnection = { actions.onAddConnection() },
                onSettingsClick = { actions.onSettingsClick() },
                settingsOpen = state.leftSidebarSettingsOpen,
                onCloseSettings = { actions.onCloseSettings() },
                settingsContent = leftSidebarSettingsContent,
                onSessionClick = {
                    actions.onSessionClick(it)
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                onSessionPinToggle = { actions.onSessionPinToggle(it) },
                onSessionRename = { id, title -> actions.onSessionRename(id, title) },
                onSessionFork = { actions.onSessionFork(it) },
                onSessionArchive = { actions.onSessionArchive(it) },
                agentPresets = state.agentPresets,
                activePresetId = state.activePresetId,
                onSelectAgentPreset = { actions.onSelectAgentPreset(it) },
                presetSyncing = state.agentPresetsSyncing,
                presetSyncedAtMillis = state.agentPresetsSyncedAt,
                presetSyncError = state.agentPresetsSyncError,
                presetSwitchingId = state.presetSwitchingId,
                onRefreshAgentPresets = { actions.onRefreshAgentPresets() },
                onNewSessionInWorkspace = { cwd, workspaceId ->
                    actions.onNewSessionInWorkspace(cwd, workspaceId)
                    showSidebar = false
                    animateOffsetTo(0f)
                },
                hostDirectoryListing = state.hostDirectoryListing,
                hostDirectoryLoading = state.hostDirectoryLoading,
                hostDirectoryError = state.hostDirectoryError,
                onBrowseHostDirectory = { actions.onBrowseHostDirectory(it) },
                onCreateHostDirectory = { p, n -> actions.onCreateHostDirectory(p, n) },
                onCreateWorkspace = { actions.onCreateWorkspace(it) },
                onRenameWorkspace = { id, title -> actions.onRenameWorkspace(id, title) },
                onDeleteWorkspace = { actions.onDeleteWorkspace(it) },
                onArchiveWorkspace = { id, title, sids -> actions.onArchiveWorkspace(id, title, sids) },
            )

        // ---- 右侧边栏（在主页面下层，常驻挂载；隐藏时跳过绘制、后台任务由 presence 控制） ----
        androidx.compose.runtime.CompositionLocalProvider(
            LocalSidebarMoving provides sidebarMotion,
            LocalSidebarPresence provides sidebarPresence,
        ) {
            if (rightSidebarContent != null) {
                // 自定义右侧边栏（BOT 模式）自行处理状态栏/导航栏内边距，让专属背景可以从屏幕顶端铺满到底端；
                // propagateMinConstraints=true 确保二次左拖全屏时将 84%→100% 精确宽度约束透传到子侧栏。
                Box(
                    propagateMinConstraints = true,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .sidebarDynamicWidth(
                            baseFraction = 0.84f,
                            expandProgress = { rightSidebarFullscreenFraction() },
                        )
                        .sidebarRevealLayer(
                            isRightSide = true,
                            reveal = { rightSidebarRevealFraction() },
                            depthShiftPx = revealDepthShiftPx,
                            maxBlurPx = revealMaxBlurPx,
                            blurCache = rightRevealBlurCache,
                        )
                ) {
                    rightSidebarContent()
                }
            } else {
                ReplicaRightSidebar(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .sidebarDynamicWidth(
                            baseFraction = 0.84f,
                            expandProgress = { rightSidebarFullscreenFraction() },
                        )
                        .sidebarRevealLayer(
                            isRightSide = true,
                            reveal = { rightSidebarRevealFraction() },
                            depthShiftPx = revealDepthShiftPx,
                            maxBlurPx = revealMaxBlurPx,
                            blurCache = rightRevealBlurCache,
                        ),
                    events = state.traceEvents,
                    items = state.traceChatItems,
                    hasMoreHistory = state.traceHasMoreHistory,
                    onLoadOlderHistory = { actions.onLoadOlderHistory() },
                    turns = state.traceTurns,
                    steps = state.traceSteps,
                    speedText = state.statSpeed,
                    cacheHitText = state.statCacheHit,
                    totalText = state.statTotal,
                    usageStats = state.usageStats,
                    activeContextWindow = state.activeContextWindow,
                    selectedTab = state.rightSidebarTab,
                    onSelectTab = { actions.onRightSidebarTabSelect(it) },
                    hostHome = state.hostHome,
                    hostRemoteUrl = state.hostRemoteUrl,
                    sessionCwd = state.sessionCwd,
                )
            }
        }

        // ---- 主页面：拖动与圆角/缩放在 graphicsLayer + drawWithContent GPU 阶段完成，拖动过程中触发 0 次内容重组 ----
        val pageBorderColor = TextWhite
        Box(
            modifier = Modifier
                .sidebarPageLayer(
                    offsetProvider = { sidebarOffsetPx },
                    sidebarWidthPx = sidebarWidthPx,
                    verticalShrinkPx = verticalShrinkPx,
                    maxCornerRadiusPx = pageCornerRadiusPx,
                )
                .fillMaxSize()
                .background(MainBg)
                .drawWithContent {
                    drawContent()
                    val f = resolveSidebarPageFraction(sidebarOffsetPx, sidebarWidthPx)
                    if (f > 0.001f) {
                        // 圆角半径随展开进度增长，裁剪与描边共用同一半径
                        val r = pageCornerRadiusPx * f
                        drawRoundRect(
                            color = pageBorderColor.copy(alpha = 0.18f * f),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = borderStrokePx),
                        )
                    }
                }
        ) {
            // 消息区：默认是 dataSource 的复刻气泡列表；接 remote 时由调用方传 RemoteMessageList
            androidx.compose.runtime.CompositionLocalProvider(LocalSidebarMoving provides sidebarMotion) {
                // 高频 bottom padding 只在 MessageContentSlot 叶子节点读取，
                // 键盘/输入卡片展开的每帧变化不会重组本函数（顶栏 / 侧栏 / 形象保持稳定）。
                MessageContentSlot(
                    bottomPaddingState = bottomContentPaddingState,
                    content = messageContent,
                    listState = listState,
                )
            }

            // 顶部渐变虚化：消息滚动到顶栏 / 形象后面时柔和消隐，形成毛玻璃式过渡
            // 雾化带高度 = ChatTopFadeHeightDp（原 156dp 的一半），渐隐过渡更快收干净。
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(ChatTopFadeHeightDp)
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.00f to MainBg,
                                0.55f to MainBg.copy(alpha = 0.92f),
                                0.82f to MainBg.copy(alpha = 0.55f),
                                1.00f to MainBg.copy(alpha = 0f),
                            )
                        )
                    )
            )

            // 背板遮罩（纯实色，无渐隐）：底部只做「盖住」，不做「雾化」。
            //   · 上边界抬到收起态输入卡片的上边缘：卡片两侧 16dp 留白、卡片下方 16dp+导航栏
            //     那一整片都是实色页面底，任何会话内容都不透出；
            //   · 卡片上边缘以上不再留 44dp 渐隐带 —— 浅色主题下那层带子表现为输入栏上方
            //     一层白雾（状态行、气泡末行发灰），已按要求去掉；渐隐只保留在顶栏那一处。
            // 全部在绘制阶段算（键盘/导航栏 inset、实测卡片高度）：键盘动画期间只重绘、不重组整屏。
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .onGloballyPositioned { veilOriginInRootPx = it.positionInRoot().y }
                    .drawBehind {
                        val imePx = if (sidebarActiveState.value) 0 else imeInsets.getBottom(this)
                        val bottomPx = maxOf(imePx, navInsets.getBottom(this))
                        // 首选实测：主输入卡片上边缘（换算到这张画布的坐标）就是遮罩上边界，
                        // 遮罩严格从输入框上沿拉起，不进入卡片内部。
                        val measuredTop = composerTopInRootPx - veilOriginInRootPx
                        // 兜底（卡片还没上屏的头几帧）：底距 16dp + 卡片高度推出来的卡片上边缘。
                        val fallbackTop = size.height - bottomPx - 16.dp.toPx() - composerHeightPx
                        val veilTop = (if (measuredTop >= 0f) measuredTop else fallbackTop).coerceAtLeast(0f)
                        if (veilTop < size.height) {
                            drawRect(
                                color = MainBg,
                                topLeft = Offset(0f, veilTop),
                                size = Size(size.width, size.height - veilTop),
                            )
                        }
                    }
            )

            // 「回到底部」悬浮箭头：贴在整摞输入栏正上方（斜杠菜单弹出时自动再上抬），
            // 用户上滑离开底部时淡入，点一下回到最新内容。画在输入栏之前（z 序更低）：
            // 输入栏还没测出高度的头几帧，箭头会被输入卡片盖住，不会闪在卡片上。
            ChatJumpToLatestButton(
                listState = listState,
                reverseLayout = reverseMessageLayout,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset {
                        val imePx = if (sidebarActiveState.value) 0 else imeInsets.getBottom(this)
                        val bottomPx = maxOf(imePx, navInsets.getBottom(this))
                        // 没测到整摞高度时退回输入卡片高度（斜杠菜单未展开时两者一致）
                        val stackPx = if (inputStackHeightPx > 0) inputStackHeightPx else inputBarHeightPx
                        IntOffset(
                            0,
                            chatJumpArrowBottomPx(
                                bottomInsetPx = bottomPx,
                                barPaddingPx = 16.dp.roundToPx(),
                                stackHeightPx = stackPx,
                                gapPx = ChatJumpArrowGapDp.roundToPx(),
                            ),
                        )
                    },
            )

            // 悬浮底部输入栏（在 layout 阶段跟随键盘高度变化，顺滑零重组）；
            // ignoreIme 状态读取下沉到 InputBarSlot 叶子，避免侧栏位移刚过 0.5px 时重组整屏。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .offset {
                        val imePx = if (sidebarActiveState.value) 0 else imeInsets.getBottom(this)
                        val bottomPx = maxOf(imePx, navInsets.getBottom(this))
                        IntOffset(0, -bottomPx)
                    }
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    // 在 padding 之后量：得到整摞输入栏（斜杠菜单 + dock + 卡片）的内容高度，
                    // 给「回到底部」箭头定位用，不影响 bottomContentPaddingDp 那套卡片高度口径
                    .onSizeChanged { inputStackHeightPx = it.height }
            ) {
                InputBarSlot(ignoreImeState = sidebarActiveState) { ignoreIme ->
                    ReplicaInputBar(
                        input = state.input,
                        onInputChange = { actions.onInputChange(it) },
                        onSend = { actions.onSend(it) },
                        onSendWithMode = { text, modeOverride -> actions.onSendWithMode(text, modeOverride) },
                        onSendFork = { text -> actions.onSendFork(text) },
                        onCancel = { actions.onCancel() },
                        isRunning = state.isRunning,
                        promptMode = state.promptMode,
                        onPromptModeToggle = { actions.onPromptModeToggle() },
                        queuedItems = state.queuedItems,
                        onSteerQueuedItem = { actions.onSteerQueuedItem(it) },
                        onEditQueuedItem = { id, txt -> actions.onEditQueuedItem(id, txt) },
                        onRemoveQueuedItem = { actions.onRemoveQueuedItem(it) },
                        onSteerAllQueued = { actions.onSteerAllQueued() },
                        modelName = state.currentModelName,
                        mentionCandidates = state.mentionCandidates,
                        permissionLabel = state.permissionLabel,
                        permissionValue = state.permissionValue,
                        permissionOptions = state.permissionOptions,
                        pendingAttachments = state.pendingAttachments,
                        slashCommands = state.slashCommands,
                        slashSkills = state.slashSkills,
                        onSlashMenuOpen = { actions.onSlashMenuOpen() },
                        onModelClick = { actions.onModelClick() },
                        onPermissionClick = { actions.onPermissionClick() },
                        onSelectPermission = { actions.onSelectPermission(it) },
                        onPickAlbum = { actions.onPickAlbum() },
                        onTakePhoto = { actions.onTakePhoto() },
                        onPickFile = { actions.onPickFile() },
                        onRemoveAttachment = { actions.onRemoveAttachment(it) },
                        onRetryAttachment = { actions.onRetryAttachment(it) },
                        onOpenAttachmentExternal = { actions.onOpenAttachmentExternal(it) },
                        onExecuteSlashCommand = { actions.onExecuteSlashCommand(it) },
                        onOpenFeedback = { actions.onOpenFeedback() },
                        todos = state.todos,
                        goal = state.goal,
                        planMode = state.planMode,
                        runningCommands = state.runningCommands,
                        onInterruptCommand = { actions.onInterruptCommand(it) },
                        ignoreIme = ignoreIme,
                        onCardHeightChanged = { inputBarHeightPx = it },
                        onComposerHeightChanged = { composerHeightPx = it },
                        onComposerTopChanged = { composerTopInRootPx = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 展开时点主页面任意处收起侧边栏（左或右）：透明无波纹点击层，不压黑主页面；
            // 一旦触发收起（showSidebar/showRightSidebar 置 false）立即撤除，不阻塞连续操作。
            SidebarScrimOverlay(
                visible = { showSidebar || showRightSidebar },
                onClose = closeSidebars,
            )
        }

        // 标准模式（HARNESS）不再显示顶部 bot 形象模块；BOT 模式保持原样。
        val isBotMode = state.selectedMode == ChatMode.BOT
        // 顶栏三点二级菜单的当前会话上下文：置顶/重命名/归档状态从左侧栏会话列表同步读取。
        val currentSession = remember(state.folders, state.currentSessionId) {
            state.folders.firstNotNullOfOrNull { folder ->
                folder.sessions.firstOrNull { it.id == state.currentSessionId }
            }
        }

        // 悬浮顶栏：独立覆盖层，头像/胶囊的点击是 tap，不会被根容器的横向拖动手势吞掉；
        // statusBarsPadding 给系统状态栏留出空间（MainActivity 是 edge-to-edge）
        // 标准模式连接状态胶囊收进顶栏中间（正在连接 / 成功 / 异常可点重连）：
        // 形象模块移除后，连接/重试通知仍要可见可点；BOT 模式继续由形象下方气泡承载，顶栏保持空。
        ReplicaTopBar(
            isBotMode = isBotMode,
            connectionBannerText = if (!isBotMode) state.connectionBannerText else null,
            connectionBannerBusy = !isBotMode && state.connectionBannerBusy,
            connectionBannerSuccess = !isBotMode && state.connectionBannerSuccess,
            connectionBannerError = !isBotMode && state.connectionBannerError,
            onBannerClick = { actions.onBannerClick() },
            modifier = Modifier
                .graphicsLayer {
                    val total = sidebarOffsetPx
                    val fraction = (sidebarOffsetPx.absoluteValue / sidebarWidthPx).coerceIn(0f, 1f)
                    translationX = total
                    translationY = gapPx * fraction
                }
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 8.dp, start = 16.dp, end = 16.dp),
            onMenuClick = {
                showSidebar = true
                showRightSidebar = false
                animateOffsetTo(sidebarWidthPx)
                actions.onMenuClick()
                onMenuClick()
            },
            onNewSessionClick = {
                showSidebar = false
                showRightSidebar = false
                animateOffsetTo(0f)
                // 复用「新建会话」动作：ViewModel 按当前会话所属工作区新建（当前工作区语义与侧栏新建一致）
                actions.onNewSession()
            },
            onInviteClick = {
                // 三点不再展开右侧栏：只保留原「邀请/更多」动作转发，二级菜单由 TopBar 内部弹出。
                showSidebar = false
                actions.onInviteClick()
                onInviteClick()
            },
            sessionId = state.currentSessionId,
            sessionTitle = currentSession?.title.orEmpty(),
            sessionPinned = currentSession?.pinned ?: false,
            sessionArchived = currentSession?.archived ?: false,
            onSessionPinToggle = { actions.onSessionPinToggle(state.currentSessionId) },
            onSessionRename = { title -> actions.onSessionRename(state.currentSessionId, title) },
            onSessionArchive = { actions.onSessionArchive(state.currentSessionId) },
            onOpenFiles = {
                // 「文件」仍是右侧栏内的文件页：从二级菜单选择后再展开右侧栏并直接落到文件页
                showSidebar = false
                showRightSidebar = true
                animateOffsetTo(-rightSidebarWidthPx)
                actions.onTopBarOpenFiles()
            },
            onOpenTerminal = if (actions.supportsTopBarRemoteTools()) {
                {
                    showSidebar = false
                    showRightSidebar = true
                    animateOffsetTo(-rightSidebarWidthPx)
                    actions.onTopBarOpenTerminal()
                }
            } else null,
            onOpenArtifacts = if (actions.supportsTopBarRemoteTools()) {
                {
                    showSidebar = false
                    showRightSidebar = true
                    animateOffsetTo(-rightSidebarWidthPx)
                    actions.onTopBarOpenArtifacts()
                }
            } else null,
            onShowScreen = { actions.onTopBarShowScreen() },
        )

        // 顶部居中的 bot 形象模块：只在 BOT 模式渲染（2026-12-02 按需求移除标准模式显示）：
        // - 标准模式（HARNESS）：形象与其下方气泡一律不渲染，连接状态改由顶栏中间胶囊承载
        // - BOT 模式：每个 BOT 独立显示自己的形象（含单聊与群聊当前发言 BOT），与标准模式完全隔离
        val allKnownBots = state.botModeState?.bots.orEmpty()
        val visibleBots = state.botModeState?.visibleBots.orEmpty()
        val activeRemoteBot = if (isBotMode && state.activeRoomId == null) {
            visibleBots.firstOrNull { it.id == state.activeBotId } ?: visibleBots.firstOrNull()
        } else {
            null
        }
        val activeRemoteRoom = if (isBotMode && state.activeRoomId != null) {
            state.botModeState?.rooms?.firstOrNull { it.id == state.activeRoomId }
        } else {
            null
        }
        val roomSpeakerMember = activeRemoteRoom?.speakerMember()
        val roomSpeakerBot = activeRemoteRoom?.speakerBotOrNull(allKnownBots)
        val activeRoomAvatars = remember(activeRemoteRoom, allKnownBots) {
            activeRemoteRoom?.resolveGroupAvatars(allKnownBots, prioritizeSpeaker = true).orEmpty()
        }
        val topTargetBotId = activeRemoteBot?.id ?: roomSpeakerBot?.id ?: roomSpeakerMember?.id
        val topTargetBotName = activeRemoteBot?.name ?: roomSpeakerBot?.name ?: roomSpeakerMember?.name
        val remoteOverridePrefs = when {
            !isBotMode -> null
            activeRemoteBot != null -> activeRemoteBot.effectiveAvatarPrefs()
            roomSpeakerBot != null -> roomSpeakerBot.effectiveAvatarPrefs()
            roomSpeakerMember != null -> roomSpeakerMember.effectiveAvatarPrefs()
            else -> null
        }
        // 「XXbot 正在干嘛」统一收进顶部形象下方的气泡：
        // - 群聊：当前发言 BOT 的名字 + 讨论状态（发言中 / 等你确认 / 已暂停）
        // - 单聊：BOT 自己在跑或排队时补一条带名字的状态（本地 DSH 轨迹更细时优先用它）
        val roomActivityText = activeRemoteRoom?.activityText(
            roomSpeakerMember?.name?.takeIf { it.isNotBlank() } ?: roomSpeakerBot?.name,
        )
        val botActivityText = if (isBotMode && activeRemoteRoom == null && !state.botAvatarSignals.running) {
            activeRemoteBot?.activityText()
        } else {
            null
        }
        // 群聊的「正在干嘛」不来自本地 DSH 轨迹，而是房间自己跑起来的状态
        val roomSignals = activeRemoteRoom?.avatarSignals()
        if (isBotMode) {
            BotAvatarModule(
                signals = roomSignals ?: state.botAvatarSignals,
                activityText = roomActivityText ?: botActivityText,
                prefsState = botAvatarPrefs,
                sizeState = sizeState,
                isBotMode = isBotMode,
                connectionText = state.connectionBannerText,
                connectionBusy = state.connectionBannerBusy,
                connectionError = state.connectionBannerError,
                onRetry = { actions.onBannerClick() },
                overridePrefs = remoteOverridePrefs,
                remoteBotId = topTargetBotId,
                remoteBotName = topTargetBotName,
                roomId = activeRemoteRoom?.id,
                groupAvatars = activeRoomAvatars,
                remoteSyncing = state.botAvatarSyncing,
                remoteCatalog = state.botAvatarCatalog,
                onSaveRemotePrefs = topTargetBotId?.let { bid ->
                    { nextPrefs -> actions.onSaveBotAvatar(bid, nextPrefs.toAvatarConfig()) }
                },
                onRandomizeRemote = topTargetBotId?.let { bid ->
                    { actions.onRandomizeBotAvatar(bid) }
                },
                modifier = Modifier
                    .graphicsLayer {
                        val total = sidebarOffsetPx
                        translationX = total
                    }
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp),
            )
        }

        // 中间对话页随侧栏展开程度同步调暗：覆盖主页面、顶栏与 BOT 形象，保持与主页面相同的圆角/位移变换。
        // 非点击层，不拦截主页面上的点击收起与顶栏按钮操作。
        SidebarPageDimLayer(
            offsetProvider = { sidebarOffsetPx },
            sidebarWidthPx = sidebarWidthPx,
            verticalShrinkPx = verticalShrinkPx,
            maxCornerRadiusPx = pageCornerRadiusPx,
            maxDimAlpha = pageDimMaxAlpha,
        )

        // 全局非阻塞操作加载胶囊（点击无法纯本地预判的按钮或正在同步远端时立刻反馈「正在 xxx…」）
        val actionLoadingLabel = state.pendingActionLabel
        if (!actionLoadingLabel.isNullOrBlank()) {
            androidx.compose.material3.Surface(
                shape = RoundedCornerShape(20.dp),
                color = com.dsh.remote.ui.screens.chat.SurfaceWhite.copy(alpha = 0.96f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    com.dsh.remote.ui.screens.chat.LinkBlue.copy(alpha = 0.35f),
                ),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = if (isBotMode) 64.dp else 56.dp),
            ) {
                androidx.compose.foundation.layout.Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = com.dsh.remote.ui.screens.chat.LinkBlue,
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text(
                        text = actionLoadingLabel,
                        fontSize = 12.5.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        color = TextWhite,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 消息区插槽的叶子包装：唯一读取高频 bottom padding 状态的地方。
 * 把状态读取下沉到这里，键盘/输入卡片展开时每帧只重组本节点及其 content 槽，
 * 不会牵动 ChatReplicaScreen 里的顶部 Bot 形象、左右侧栏等重量级组件。
 */
@Composable
private fun MessageContentSlot(
    bottomPaddingState: androidx.compose.runtime.State<Dp>,
    content: @Composable (LazyListState, Dp) -> Unit,
    listState: LazyListState,
) {
    val bottomPadding by bottomPaddingState
    content(listState, bottomPadding)
}

/** 独立叶子包装：仅让输入栏自身订阅侧栏 active 状态，避免位移越过 0.5px 时重组整屏。 */
@Composable
private fun InputBarSlot(
    ignoreImeState: androidx.compose.runtime.State<Boolean>,
    content: @Composable (ignoreIme: Boolean) -> Unit,
) {
    content(ignoreImeState.value)
}

// ---- 简版入口：独立运行，数据状态归这里管，数据源是内存假实现 ----
// folders / 模式 / 账号 / 输入这些数据状态由这里持有，
// 每帧拼成 ChatReplicaUiState 快照传给完整入口；
// 瞬态 UI 状态（侧边栏显隐、拖动、头像/名字展开）归完整入口内部管。
@Composable
fun ChatReplicaScreen(
    onMenuClick: () -> Unit = {},
    onInviteClick: () -> Unit = {}
) {
    val dataSource = remember { LocalChatReplicaDataSource() }
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var selectedMode by remember { mutableStateOf(ChatMode.BOT) }
    var selectedAccount by remember { mutableStateOf(0) }
    var accountPanelExpanded by remember { mutableStateOf(false) }
    var rightSidebarTab by remember { mutableStateOf("trajectory") }
    val folders = remember {
        mutableStateListOf<ReplicaFolder>().apply { addAll(ChatReplicaUiState().folders) }
    }
    var newSessionCounter by remember { mutableStateOf(0) }
    var forkCounter by remember { mutableStateOf(0) }

    fun updateSession(sessionId: String, transform: (ReplicaSession) -> ReplicaSession) {
        val folderIndex = folders.indexOfFirst { folder -> folder.sessions.any { it.id == sessionId } }
        if (folderIndex < 0) return
        val folder = folders[folderIndex]
        folders[folderIndex] = folder.copy(
            sessions = folder.sessions.map { if (it.id == sessionId) transform(it) else it }
        )
    }

    fun findSession(sessionId: String): ReplicaSession? =
        folders.firstNotNullOfOrNull { folder -> folder.sessions.firstOrNull { it.id == sessionId } }

    val actions = object : ChatReplicaActions {
        override fun onMenuClick() {}
        override fun onInviteClick() {}
        override fun onAvatarClick() {}
        override fun onNameClick() {}
        override fun onInputChange(text: String) { input = text }
        override fun onSend(text: String) {
            scope.launch { dataSource.send(text) }
            input = ""
        }
        override fun onModeToggle() { selectedMode = selectedMode.toggle() }
        override fun onNewSession() {
            if (folders.isEmpty()) return
            newSessionCounter += 1
            val first = folders[0]
            folders[0] = first.copy(
                sessions = first.sessions + ReplicaSession(
                    id = "sess-new-$newSessionCounter",
                    title = "新会话",
                    folder = first.id
                )
            )
        }
        override fun onCloseSidebar() {
            accountPanelExpanded = false
        }
        override fun onFolderToggle(folderId: String) {
            val index = folders.indexOfFirst { it.id == folderId }
            if (index >= 0) folders[index] = folders[index].copy(expanded = !folders[index].expanded)
        }
        override fun onSessionClick(sessionId: String) {
            // 独立运行没有后端可打开，收起侧边栏由完整入口处理
        }
        override fun onSessionPinToggle(sessionId: String) {
            updateSession(sessionId) { it.copy(pinned = !it.pinned) }
        }
        override fun onSessionRename(sessionId: String, title: String) {
            updateSession(sessionId) { it.copy(title = title) }
        }
        override fun onSessionFork(sessionId: String) {
            val source = findSession(sessionId) ?: return
            forkCounter += 1
            val copy = source.copy(
                id = "${source.id}-fork-$forkCounter",
                title = "${source.title} 副本",
                pinned = false
            )
            val folderIndex = folders.indexOfFirst { folder -> folder.sessions.any { it.id == sessionId } }
            if (folderIndex < 0) return
            val folder = folders[folderIndex]
            val at = folder.sessions.indexOfFirst { it.id == sessionId }
            val next = folder.sessions.toMutableList().apply { add(at + 1, copy) }
            folders[folderIndex] = folder.copy(sessions = next)
        }
        override fun onSessionArchive(sessionId: String) {
            updateSession(sessionId) { it.copy(archived = true) }
        }
        override fun onAccountToggle() { accountPanelExpanded = !accountPanelExpanded }
        override fun onAccountCollapse() { accountPanelExpanded = false }
        override fun onAccountSelect(index: Int) {
            selectedAccount = index
            accountPanelExpanded = false
        }
        override fun onAddConnection() {
            // 独立运行默认空实现：等 remote 的添加连接对话框
        }
        override fun onSettingsClick() {
            // 独立运行默认空实现：等 remote 的设置页
        }
        override fun onRightSidebarTabSelect(tab: String) {
            rightSidebarTab = tab
        }
    }

    val state = ChatReplicaUiState(
        input = input,
        selectedMode = selectedMode,
        selectedAccount = selectedAccount,
        accountPanelExpanded = accountPanelExpanded,
        folders = folders,
        traceItems = emptyList(),
        rightSidebarTab = rightSidebarTab,
    )
    ChatReplicaScreen(state, actions, dataSource, onMenuClick = onMenuClick, onInviteClick = onInviteClick)
}

// 独立运行的内存数据源：send 只追加用户消息，没有后端，不编造 AI 回复。
// 接 remote 时换成 GatewayChatReplicaDataSource（见 INTERFACE.md 第 5 节）。
// 侧边栏运动状态：稳定对象放进 CompositionLocal，读取 .moving 的地方只在协程/effect 中读取，
// 拖动开始/结束时不会触发整棵消息列表或侧边栏重组。
@androidx.compose.runtime.Stable
internal class SidebarMovingState {
    var moving: Boolean by mutableStateOf(false)
}

internal val LocalSidebarMoving =
    androidx.compose.runtime.compositionLocalOf { SidebarMovingState() }

/** 侧边栏可见性状态（左右各自）：常驻挂载时供后台轮询/串流协程判断是否继续工作。 */
@androidx.compose.runtime.Stable
internal class SidebarPresenceState(
    private val leftVisibleState: androidx.compose.runtime.State<Boolean>,
    private val rightVisibleState: androidx.compose.runtime.State<Boolean>,
) {
    val leftVisible: Boolean get() = leftVisibleState.value
    val rightVisible: Boolean get() = rightVisibleState.value
}

internal val LocalSidebarPresence = androidx.compose.runtime.compositionLocalOf {
    SidebarPresenceState(mutableStateOf(false), mutableStateOf(false))
}

internal class LocalChatReplicaDataSource(
    initial: List<ReplicaMessage> = initialMessages()
) : ChatReplicaDataSource {
    private val _messages = MutableStateFlow(initial)
    override val messages: StateFlow<List<ReplicaMessage>> = _messages.asStateFlow()
    override val streaming: StateFlow<Boolean> = MutableStateFlow(false)

    override suspend fun send(text: String) {
        _messages.value = _messages.value + ReplicaMessage(text, isUser = true)
    }

    override fun cancel() {}
}

// ─────────────────────────────────────────────────────────────────────────────
// 侧边栏跟手拖拽 + 展开层（v13：按主流 Drawer 交互规范重构）
// ─────────────────────────────────────────────────────────────────────────────

/** 方向锁：横向必须明显大于纵向（夹角 < 30°，tan30° ≈ 0.577）。 */
private const val SidebarDirectionLockTan = 0.577f

/** 松手速度阈值（px/s）：超过即按甩动方向切到下一个锚点。 */
private const val SidebarFlingVelocityPx = 400f

/**
 * 点击/程序触发的侧边栏开合弹簧刚度：顶部菜单按钮展开、切换 BOT/会话后收起、点主页面收起
 * 全部共用这一个值，保证开合速度与过渡效果一致（比 700 更舒缓）。
 */
private const val SidebarToggleStiffness = 450f

/** 手指拖动松手落位的弹簧刚度：保留原有跟手响应。 */
private const val SidebarFlingStiffness = 700f

/** 单帧弹簧积分步长上限（32ms，约 2 帧），防止首帧或连续短滑卡顿时单帧跳过整段动画。 */
private const val SidebarMaxFrameStepNanos = 32_000_000L

internal data class SidebarSpringStep(
    val value: Float,
    val velocity: Float,
    val finished: Boolean,
)

/** 临界阻尼弹簧单步解析积分（纯函数，与 Compose spring(DampingRatioNoBouncy, stiffness) 同公式）。 */
internal fun stepCriticallyDampedSpring(
    current: Float,
    velocity: Float,
    target: Float,
    stiffness: Float,
    dtSec: Float,
    minPx: Float,
    maxPx: Float,
    visibilityThreshold: Float = 0.5f,
): SidebarSpringStep {
    if (stiffness <= 0f || dtSec <= 0f) {
        return SidebarSpringStep(current, velocity, finished = (target - current).absoluteValue <= visibilityThreshold)
    }
    val omega = sqrt(stiffness)
    val d0 = current - target
    val e = exp(-omega * dtSec)
    val c1 = d0
    val c2 = velocity + omega * d0
    val dNext = (c1 + c2 * dtSec) * e
    val vNext = (c2 - omega * (c1 + c2 * dtSec)) * e
    var xNext = target + dNext
    var outVel = vNext
    // 仅在抵达或越过目标方向边界时直接收束结束；反向小幅回抖钳在非目标壁内继续推进
    if (target > current && xNext >= target) {
        return SidebarSpringStep(target.coerceIn(minPx, maxPx), 0f, finished = true)
    }
    if (target < current && xNext <= target) {
        return SidebarSpringStep(target.coerceIn(minPx, maxPx), 0f, finished = true)
    }
    if (xNext < minPx) {
        xNext = minPx
        if (outVel < 0f) outVel = 0f
    } else if (xNext > maxPx) {
        xNext = maxPx
        if (outVel > 0f) outVel = 0f
    }
    val finished = (target - xNext).absoluteValue <= visibilityThreshold &&
        outVel.absoluteValue <= visibilityThreshold
    return SidebarSpringStep(
        value = if (finished) target.coerceIn(minPx, maxPx) else xNext,
        velocity = if (finished) 0f else outVel,
        finished = finished,
    )
}

/** 主页面随侧栏位移的展开进度（0..1），同时驱动圆角、缩放、描边与调暗。 */
internal fun resolveSidebarPageFraction(offsetPx: Float, sidebarWidthPx: Float): Float {
    if (sidebarWidthPx <= 0f) return 0f
    return (offsetPx.absoluteValue / sidebarWidthPx).coerceIn(0f, 1f)
}

/**
 * 主页面/调暗层共用的位移、纵向微缩与动态圆角裁剪变换。
 * 圆角形状按当前进度在 graphicsLayer 更新块内重建，确保 RenderNode 的 outline 随每帧半径刷新
 * （复用同一个 Shape 实例可能命中 outline 缓存，导致圆角停留在首帧或完全不显示）。
 */
private fun Modifier.sidebarPageLayer(
    offsetProvider: () -> Float,
    sidebarWidthPx: Float,
    verticalShrinkPx: Float,
    maxCornerRadiusPx: Float,
): Modifier = graphicsLayer {
    val total = offsetProvider()
    val f = resolveSidebarPageFraction(total, sidebarWidthPx)
    translationX = total
    if (f > 0.001f && size.height > 1f) {
        val sy = ((size.height - verticalShrinkPx * f) / size.height).coerceIn(0.8f, 1f)
        scaleY = sy
        shape = RoundedCornerShape((maxCornerRadiusPx * f).toDp())
        clip = true
    } else {
        scaleY = 1f
        shape = RectangleShape
        clip = false
    }
}

/** 覆盖在中间对话页上方的非交互调暗层：黑色蒙层透明度随侧栏展开进度线性增长。 */
@Composable
private fun SidebarPageDimLayer(
    offsetProvider: () -> Float,
    sidebarWidthPx: Float,
    verticalShrinkPx: Float,
    maxCornerRadiusPx: Float,
    maxDimAlpha: Float,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .sidebarPageLayer(
                offsetProvider = offsetProvider,
                sidebarWidthPx = sidebarWidthPx,
                verticalShrinkPx = verticalShrinkPx,
                maxCornerRadiusPx = maxCornerRadiusPx,
            )
            .drawBehind {
                val f = resolveSidebarPageFraction(offsetProvider(), sidebarWidthPx)
                if (f > 0.001f) {
                    drawRect(color = Color.Black.copy(alpha = maxDimAlpha * f))
                }
            },
    )
}

/**
 * 单侧边栏展开进度（0..1，纯函数，便于单测）：
 *  · 左侧栏只响应正向偏移（offsetPx > 0），负向时恒为 0；
 *  · 右侧栏只响应负向偏移（offsetPx < 0），正向时恒为 0。
 */
internal fun resolveSidebarRevealFraction(
    offsetPx: Float,
    sidebarWidthPx: Float,
    isRightSide: Boolean,
): Float {
    if (sidebarWidthPx <= 0f) return 0f
    val signed = if (isRightSide) -offsetPx else offsetPx
    return (signed / sidebarWidthPx).coerceIn(0f, 1f)
}

/**
 * 单侧边栏进入全屏的扩展进度（0..1，纯函数，便于单测）：
 *  · 在 0..sidebarWidthPx（常规展开区间）恒为 0，零宽度重排；
 *  · 在 sidebarWidthPx..screenWidthPx（二次拖拽全屏区间）线性增长到 1，撑满 100% 屏宽。
 */
internal fun resolveSidebarFullscreenFraction(
    offsetPx: Float,
    sidebarWidthPx: Float,
    screenWidthPx: Float,
    isRightSide: Boolean,
): Float {
    val span = screenWidthPx - sidebarWidthPx
    if (span <= 0f) return 0f
    val signed = if (isRightSide) -offsetPx else offsetPx
    return ((signed - sidebarWidthPx) / span).coerceIn(0f, 1f)
}

/** 限制松手甩动初速度上限：避免高刷屏快速轻甩瞬间撞上边界而跳过滑动动画。 */
internal fun resolveSidebarMaxFlingVelocityPx(
    screenWidthPx: Float,
    systemMaxFlingVelocityPx: Float,
): Float {
    val screenScaledCap = (screenWidthPx * 5.0f).coerceAtLeast(1800f)
    return if (systemMaxFlingVelocityPx > 0f && systemMaxFlingVelocityPx.isFinite()) {
        minOf(systemMaxFlingVelocityPx, screenScaledCap)
    } else {
        screenScaledCap
    }
}

/** 静止态尺寸变化时重对齐侧栏锚点位移（拖动/动画途中不应调用）。 */
internal fun resolveSidebarRealignOffsetPx(
    showLeft: Boolean,
    showRight: Boolean,
    isFullscreen: Boolean,
    sidebarWidthPx: Float,
    rightSidebarWidthPx: Float,
    screenWidthPx: Float,
): Float = when {
    showLeft -> if (isFullscreen) screenWidthPx else sidebarWidthPx
    showRight -> if (isFullscreen) -screenWidthPx else -rightSidebarWidthPx
    else -> 0f
}

/** 展开后二次拖拽进入全屏的触发阈值（px）：越过 82%→100% 行程的 45%（约 90% 屏宽）。 */
internal fun resolveSidebarFullscreenThresholdPx(
    sidebarWidthPx: Float,
    screenWidthPx: Float,
): Float = sidebarWidthPx + (screenWidthPx - sidebarWidthPx).coerceAtLeast(0f) * 0.45f

/** 一次侧边栏拖动手势起手时的状态归属：用于区分「从已打开侧收起/进全屏」与「关闭后立即开另一侧」。 */
internal data class SwipeStartState(
    val startOffsetPx: Float,
    val sideLock: Int,
    val allowFullscreen: Boolean = false,
)

/**
 * 判定新一次手势起手的归属：
 *  · 当前明确开着左栏/右栏时，锁死在对应侧（单次不松手不会误滑穿到另一侧），且允许再次向外拖拽进入全屏；
 *  · 当前已关闭（含收起弹簧尚未归零的途中/残余尾巴）时，视作从中间页新发起的手势，
 *    按本次滑动方向直接锁定目标侧，停在常规 82% 展开，支持关闭一侧后零等待连续滑开另一侧。
 */
internal fun resolveSwipeStartState(
    showLeft: Boolean,
    showRight: Boolean,
    currentOffsetPx: Float,
    swipeDirection: Int,
): SwipeStartState = when {
    showLeft -> SwipeStartState(
        startOffsetPx = currentOffsetPx.coerceAtLeast(1f),
        sideLock = 1,
        allowFullscreen = true,
    )
    showRight -> SwipeStartState(
        startOffsetPx = currentOffsetPx.coerceAtMost(-1f),
        sideLock = -1,
        allowFullscreen = true,
    )
    else -> SwipeStartState(
        startOffsetPx = 0f,
        sideLock = when {
            swipeDirection > 0 -> 1
            swipeDirection < 0 -> -1
            else -> 0
        },
        allowFullscreen = false,
    )
}

/**
 * 松手落位判定（纯函数，便于单测）：
 *  · |velocity| > 400px/s → 甩到速度方向上的下一个锚点；
 *  · 否则按位置阈值吸附：常规区间按 50%（关闭/展开），全屏扩展区间按 45%（常规展开/全屏）；
 *  · 锚点范围遵守两次滑动规则：从左/右栏起手只能回本侧（含全屏）或中间页；从中间页起手只开常规 82%；
 *  · 关闭旧侧途中有少量反向残余时，按目标侧钳位有效起点，避免快速甩开另一侧被吸回 0。
 */
internal fun resolveSidebarTargetPx(
    currentPx: Float,
    velocityPx: Float,
    startPx: Float,
    sideLock: Int,
    sidebarWidthPx: Float,
    rightSidebarWidthPx: Float,
    screenWidthPx: Float = sidebarWidthPx,
    allowFullscreen: Boolean = false,
): Float {
    val side = when {
        startPx > 0f -> 1
        startPx < 0f -> -1
        else -> sideLock
    }
    val hasFullscreen = allowFullscreen && screenWidthPx > sidebarWidthPx + 1f
    val anchors = when (side) {
        1 -> if (hasFullscreen) listOf(0f, sidebarWidthPx, screenWidthPx) else listOf(0f, sidebarWidthPx)
        -1 -> if (hasFullscreen) listOf(-screenWidthPx, -rightSidebarWidthPx, 0f) else listOf(-rightSidebarWidthPx, 0f)
        else -> listOf(-rightSidebarWidthPx, 0f, sidebarWidthPx)
    }.sorted()
    val effectiveCurrentPx = when {
        startPx == 0f && side == 1 -> currentPx.coerceAtLeast(0f)
        startPx == 0f && side == -1 -> currentPx.coerceAtMost(0f)
        else -> currentPx
    }
    return when {
        velocityPx > SidebarFlingVelocityPx ->
            anchors.firstOrNull { it > effectiveCurrentPx + 0.5f } ?: anchors.last()
        velocityPx < -SidebarFlingVelocityPx ->
            anchors.lastOrNull { it < effectiveCurrentPx - 0.5f } ?: anchors.first()
        hasFullscreen && side == 1 -> {
            val fsThreshold = resolveSidebarFullscreenThresholdPx(sidebarWidthPx, screenWidthPx)
            when {
                effectiveCurrentPx >= fsThreshold -> screenWidthPx
                effectiveCurrentPx >= sidebarWidthPx * 0.5f -> sidebarWidthPx
                else -> 0f
            }
        }
        hasFullscreen && side == -1 -> {
            val fsThreshold = resolveSidebarFullscreenThresholdPx(rightSidebarWidthPx, screenWidthPx)
            when {
                effectiveCurrentPx <= -fsThreshold -> -screenWidthPx
                effectiveCurrentPx <= -rightSidebarWidthPx * 0.5f -> -rightSidebarWidthPx
                else -> 0f
            }
        }
        else -> anchors.minByOrNull { (it - effectiveCurrentPx).absoluteValue } ?: 0f
    }
}

/**
 * 侧边栏跟手拖拽手势（v13，对齐主流 Drawer 交互）：
 *
 *  1. 按下即取样（VelocityTracker + 累计位移），slop 内页面不动；
 *  2. 系统 touchSlop（约 8dp）判定方向：
 *     · 横向先到 slop 且 |Δy| < |Δx|·tan30° → 接管手势；
 *       此时才回调 onSwipeArmed（挂载侧栏、冻结流式刷新、收键盘）并紧接着 onSwipeStarted，
 *       避免横向子组件/轮播还在判定阶段就被误预挂载；
 *       在锁定帧重新记起点：slop 内累计位移一律不补发，只应用当前事件增量并进入 1:1 跟手，
 *     · 纵向先到 slop，或横向位移角度不够（>30°）→ 本次触摸周期内不再响应侧边栏，
 *       直接放手不消费，交给列表滚动 / 子层横向组件；
 *  3. 接管后每个 delta 都消费并交给 onSwipeDelta 做位移与边界截断；
 *  4. 未接管就被子层消费（横向滚动组件 / 文本框选字）→ 放手；
 *  5. 抬手统一回调 onSwipeFinished：接管过的带 VelocityTracker 速度走弹簧落位，没接管的只收尾。
 */
internal fun Modifier.sidebarSwipeGesture(
    key: Any?,
    maxFlingVelocityPx: Float = Float.MAX_VALUE,
    onSwipeArmed: (direction: Int) -> Unit,
    onSwipeStarted: (direction: Int) -> Unit,
    onSwipeDelta: (Float) -> Unit,
    onSwipeFinished: (velocityPx: Float, wasSwiping: Boolean) -> Unit,
): Modifier = this.pointerInput(key) {
    // 与子层横向滚动组件使用同一系统 touchSlop：同一帧越过阈值时子层先消费，根手势自动让位
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var dxTotal = 0f
        var dyTotal = 0f
        var swiping = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (change.changedToUpIgnoreConsumed()) {
                tracker.addPointerInputChange(change)
                break
            }
            // 还没接管就被子层消费：横向滚动组件 / 文本框选字优先，本次放手
            if (!swiping && change.isConsumed) break
            val delta = if (swiping) change.positionChangeIgnoreConsumed() else change.positionChange()
            tracker.addPointerInputChange(change)
            if (swiping) {
                if (delta.x != 0f) onSwipeDelta(delta.x)
                // 接管后整段手势都消费：纵向抖动也不让底层列表跟着滚（锁定底层滚动）
                change.consume()
            } else {
                dxTotal += delta.x
                dyTotal += delta.y
                val adx = dxTotal.absoluteValue
                val ady = dyTotal.absoluteValue
                if (adx >= touchSlop || ady >= touchSlop) {
                    if (adx >= touchSlop && ady < adx * SidebarDirectionLockTan) {
                        swiping = true
                        // 解锁时重新记起点：起手判定阈值内累计的位移一律不补发，
                        // 只应用当前事件的最后一帧增量，避免第一帧把整段 slop 位移一次性补上造成跳变。
                        val direction = if (dxTotal > 0f) 1 else -1
                        onSwipeArmed(direction)
                        onSwipeStarted(direction)
                        if (delta.x != 0f) onSwipeDelta(delta.x)
                        change.consume()
                    } else {
                        // 纵向滚动或角度超过 30°：本次触摸周期内不再响应侧边栏
                        break
                    }
                }
            }
        }
        val rawVelocityPx = if (swiping) tracker.calculateVelocity().x else 0f
        val safeVelocityPx = when {
            !swiping || !rawVelocityPx.isFinite() -> 0f
            maxFlingVelocityPx.isFinite() && maxFlingVelocityPx > 0f ->
                rawVelocityPx.coerceIn(-maxFlingVelocityPx, maxFlingVelocityPx)
            else -> rawVelocityPx
        }
        onSwipeFinished(safeVelocityPx, swiping)
    }
}

/** 独立小组件：只在这里读取侧边栏 active 状态，避免拖动边界变化时重组整屏或重型侧栏。 */
@Composable
internal fun SidebarBackHandler(active: () -> Boolean, onBack: () -> Unit) {
    val enabled by remember { derivedStateOf { active() } }
    BackHandler(enabled = enabled, onBack = onBack)
}

/** 主页面上的透明点击收起层：显隐只在独立小组件内重组，不压黑主页面、无水波纹闪烁。 */
@Composable
private fun SidebarScrimOverlay(
    visible: () -> Boolean,
    onClose: () -> Unit,
) {
    val shown by remember { derivedStateOf { visible() } }
    if (shown) {
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClose,
                )
        )
    }
}

/**
 * 侧边栏动态宽度：在 layout 阶段按 [expandProgress] 将宽度从 [baseFraction] 平滑插值到 100% 屏宽，
 * 常规 0%..82% 展开阶段 [expandProgress] 恒为 0，零宽度重排与内容重组。
 */
private fun Modifier.sidebarDynamicWidth(
    baseFraction: Float,
    expandProgress: () -> Float,
): Modifier = this.layout { measurable, constraints ->
    val maxW = constraints.maxWidth
    val targetW = if (maxW == Constraints.Infinity) {
        constraints.minWidth
    } else {
        val baseW = maxW * baseFraction
        val p = expandProgress().coerceIn(0f, 1f)
        (baseW + (maxW - baseW) * p).roundToInt().coerceIn(constraints.minWidth, maxW)
    }
    val placeable = measurable.measure(
        constraints.copy(minWidth = targetW, maxWidth = targetW)
    )
    layout(placeable.width, placeable.height) {
        placeable.placeRelative(0, 0)
    }
}

/**
 * 侧边栏模糊缓存：按 2px 步进量化并缓存 Compose RenderEffect，
 * 避免跟手拖动 / 弹簧动画期间每帧重复创建底层 RenderEffect 对象并频繁重算离屏高斯模糊。
 * Android 12 以下或半径 <= 1.0px 时返回 null（无离屏缓冲开销）。
 */
private class SidebarBlurCache {
    private var lastStep: Int = 0
    private var lastEffect: androidx.compose.ui.graphics.RenderEffect? = null

    fun getOrNull(radiusPx: Float): androidx.compose.ui.graphics.RenderEffect? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || radiusPx <= 1.0f) {
            lastStep = 0
            lastEffect = null
            return null
        }
        val step = (radiusPx / 2f).roundToInt().coerceAtLeast(1)
        if (step != lastStep || lastEffect == null) {
            val r = step * 2f
            lastStep = step
            lastEffect = android.graphics.RenderEffect.createBlurEffect(
                r,
                r,
                android.graphics.Shader.TileMode.CLAMP,
            ).asComposeRenderEffect()
        }
        return lastEffect
    }
}

/**
 * 侧边栏展开层：「由模糊变清晰 + 从屏幕内向外推出」。
 *
 * 全部读写都在绘制阶段（graphicsLayer / drawWithContent）完成：拖动中每帧只更新这一层的
 * 渲染参数，不触发任何内容重组 —— 和主页面位移同一套口径，保证满帧跟手。
 *   · scale：0.90 → 1.00，锚点固定在屏幕外缘，像被从屏幕深处推到台前；
 *   · translateX：展开前向屏幕内侧压 [depthShiftPx]，到位归 0（「推出来」的那口气）；
 *   · blur：展开初段整层高斯模糊，半径由 [maxBlurPx] 线性退到 0，隐藏与到位立即清空 effect；
 *   · 完全收起（reveal <= 0）时跳过绘制并移出屏幕外：常驻挂载但不产生绘制或命中开销。
 *
 * @param isRightSide 右侧栏锚点在屏幕右缘，缩放/位移方向与左侧栏镜像。
 * @param reveal 展开进度 0..1（在绘制阶段调用，读的是拖动/落位的位移状态）。
 * @param depthShiftPx 展开初段向屏幕内侧的压深（px）。
 * @param maxBlurPx 完全收起时的最大模糊半径（px），随展开线性退到 0。
 * @param blurCache 量化缓存，避免每帧分配新 RenderEffect。
 */
private fun Modifier.sidebarRevealLayer(
    isRightSide: Boolean,
    reveal: () -> Float,
    depthShiftPx: Float,
    maxBlurPx: Float,
    blurCache: SidebarBlurCache,
): Modifier = this
    .drawWithContent {
        // 完全收起（被主页面盖住）时不绘制：常驻挂载/隐藏状态下不产生任何绘制开销
        if (reveal() > 0.001f) drawContent()
    }
    .graphicsLayer {
        val f = reveal().coerceIn(0f, 1f)
        val hidden = f <= 0.001f
        val dir = if (isRightSide) 1f else -1f
        transformOrigin = TransformOrigin(if (isRightSide) 1f else 0f, 0.5f)
        // 常驻挂载：完全收起时移出屏幕外并 alpha=0，命中测试随图层位移一起失效，不会拦截主页面交互。
        alpha = if (hidden) 0f else 1f
        scaleX = 0.90f + 0.10f * f
        scaleY = 0.94f + 0.06f * f
        translationX = if (hidden) {
            dir * (size.width + depthShiftPx)
        } else {
            dir * depthShiftPx * (1f - f)
        }
        val blurRadius = if (hidden) 0f else maxBlurPx * (1f - f)
        renderEffect = blurCache.getOrNull(blurRadius)
    }
