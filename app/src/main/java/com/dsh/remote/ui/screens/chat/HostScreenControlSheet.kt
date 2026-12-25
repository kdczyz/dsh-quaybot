package com.dsh.remote.ui.screens.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dsh.remote.ui.GatewayViewModel
import com.dsh.remote.ui.screens.LocalSidebarPresence
import com.dsh.remote.ui.screens.SidebarPresenceState

/**
 * 将 ViewModel 中当前活跃连接的物理主屏状态接到 DSH 同款屏幕卡片。
 * 供 Codex / Antigravity 右侧栏与 Hermes 等没有 DSH BotMode 页面的会话复用。
 */
@Composable
internal fun HostScreenSidebarCardForVm(
    vm: GatewayViewModel,
    hostKey: String,
    hostHome: String,
    isUsageTabActive: Boolean,
    onOpenHomeFiles: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    HostScreenSidebarCard(
        hostInfo = vm.hostScreenInfo,
        streamState = vm.hostScreenStreamState,
        hostKey = hostKey,
        isUsageTabActive = isUsageTabActive,
        hostHome = hostHome,
        streamRequested = vm.hostScreenStreamRequested,
        cursorPosFlow = vm.hostScreenCursorPos,
        cursorShapeFlow = vm.hostScreenCursorShape,
        statsFlow = vm.hostScreenStats,
        toggleBusy = vm.hostScreenToggleBusy,
        actionError = vm.hostScreenActionError,
        onToggleEnabled = { enabled -> vm.setHostScreenEnabled(enabled) },
        onRefreshState = { vm.refreshHostScreenState() },
        onOpenStream = { vm.requestOpenHostScreen() },
        onCloseStream = { vm.closeHostScreenWs() },
        onSetStreamPaused = { paused -> vm.setHostScreenStreamPaused(paused) },
        onAttachSurface = { surface -> vm.attachHostScreenSurface(surface) },
        onDetachSurface = { surface -> vm.detachHostScreenSurface(surface) },
        onTakeover = { force -> vm.takeoverHostScreen(force) },
        onRelease = { vm.releaseHostScreen() },
        onDismissConflict = { vm.dismissHostScreenConflict() },
        onSendInput = { input, overwriteMove -> vm.sendHostScreenInput(input, overwriteMove) },
        onOpenHomeFiles = onOpenHomeFiles,
        modifier = modifier,
    )
}

/**
 * 非 DSH 连接（Codex / Antigravity / Hermes）点击顶栏「显示屏幕」时弹出的远程屏幕控制面板。
 * 内部复用 DSH 的全屏接管 / 横屏 / 悬浮窗 / 权限接管与输入能力。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HostScreenControlSheet(
    vm: GatewayViewModel,
    hostKey: String,
    hostHome: String,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val presence = remember {
        SidebarPresenceState(mutableStateOf(true), mutableStateOf(true))
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SidebarBg,
    ) {
        CompositionLocalProvider(LocalSidebarPresence provides presence) {
            HostScreenSidebarCardForVm(
                vm = vm,
                hostKey = hostKey,
                hostHome = hostHome,
                isUsageTabActive = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}
