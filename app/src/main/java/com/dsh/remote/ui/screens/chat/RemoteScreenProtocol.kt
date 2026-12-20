package com.dsh.remote.ui.screens.chat

import android.view.KeyEvent as AndroidKeyEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/**
 * 远程屏幕输入协议（对标 RustDesk 的键鼠事件模型，并适配本项目的两种画面通道）。
 *
 * 设计原则：
 * - 触控层只产出与平台无关的 [RemotePointerEvent]，坐标统一使用「远端屏幕像素」；
 * - 编码层按通道生成线上 JSON：
 *   - 标准模式（物理主屏 DSHV）：坐标归一化为 [0,1]，按键为 X11 keysym 组合；
 *   - BOT 模式（虚拟屏 DSH1）：坐标为远端像素，滚轮使用 `clicks`；
 * - 键盘沿用「keysym 组合」而非原始扫描码，因为服务端 XTest / CGEvent / SendInput 都接受组合，
 *   同时保持与现有网关的兼容；IME 文本仍走 `kind=type`，特殊键走 `kind=key`。
 */
internal enum class RemoteScreenKind {
    /** 标准模式：宿主机物理主屏幕（DSHV / MediaCodec / 归一化坐标） */
    HOST,

    /** BOT 模式：隔离虚拟屏（DSH1 脏块 / 像素坐标） */
    BOT,
}

/** 鼠标按键编号沿用 X11：1=左键，2=中键，3=右键。 */
internal enum class RemoteMouseButton(val wireCode: Int) {
    LEFT(1),
    MIDDLE(2),
    RIGHT(3),
}

/** 与平台无关的指针事件，坐标是远端屏幕像素。 */
internal sealed interface RemotePointerEvent {
    val x: Float
    val y: Float

    data class Move(override val x: Float, override val y: Float) : RemotePointerEvent
    data class Click(
        val button: RemoteMouseButton,
        override val x: Float,
        override val y: Float,
        val double: Boolean = false,
    ) : RemotePointerEvent

    data class Down(
        val button: RemoteMouseButton,
        override val x: Float,
        override val y: Float,
    ) : RemotePointerEvent

    data class Up(
        val button: RemoteMouseButton,
        override val x: Float,
        override val y: Float,
    ) : RemotePointerEvent

    /** deltaY > 0 表示滚轮向下（内容上移），与现有 DSHV / BOT 后端符号约定一致。 */
    data class Wheel(
        override val x: Float,
        override val y: Float,
        val deltaY: Int,
    ) : RemotePointerEvent
}

/** 一次性修饰键（对应 RustDesk 的 Ctrl / Alt / Shift / Cmd 修饰位）。 */
internal enum class RemoteModifier(val comboName: String) {
    CTRL("ctrl"),
    ALT("alt"),
    SHIFT("shift"),
    META("super"),
}

internal data class RemoteModifierState(val active: Set<RemoteModifier> = emptySet()) {
    fun toggled(modifier: RemoteModifier): RemoteModifierState =
        if (modifier in active) RemoteModifierState(active - modifier) else RemoteModifierState(active + modifier)

    /** 组合键顺序固定：ctrl → alt → shift → super，最后是主键。 */
    fun combo(key: String): String {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return ""
        val parts = buildList {
            for (modifier in ORDER) if (modifier in active) add(modifier.comboName)
            add(trimmed)
        }
        return parts.joinToString("+")
    }

    companion object {
        val ORDER = listOf(
            RemoteModifier.CTRL,
            RemoteModifier.ALT,
            RemoteModifier.SHIFT,
            RemoteModifier.META,
        )
        val EMPTY = RemoteModifierState()
    }
}

/**
 * Android KeyEvent → 服务端 keysym 名称。
 * 这些名称同时被 Linux X11（XStringToKeysym）、BOT 驱动（Xlib）和 macOS 主机端识别。
 */
internal object RemoteKeyCatalog {
    private val specialByAndroidCode: Map<Int, String> = mapOf(
        AndroidKeyEvent.KEYCODE_ESCAPE to "Escape",
        AndroidKeyEvent.KEYCODE_TAB to "Tab",
        AndroidKeyEvent.KEYCODE_ENTER to "Return",
        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER to "Return",
        AndroidKeyEvent.KEYCODE_DEL to "BackSpace",
        AndroidKeyEvent.KEYCODE_FORWARD_DEL to "Delete",
        AndroidKeyEvent.KEYCODE_INSERT to "Insert",
        AndroidKeyEvent.KEYCODE_MOVE_HOME to "Home",
        AndroidKeyEvent.KEYCODE_MOVE_END to "End",
        AndroidKeyEvent.KEYCODE_PAGE_UP to "Prior",
        AndroidKeyEvent.KEYCODE_PAGE_DOWN to "Next",
        AndroidKeyEvent.KEYCODE_DPAD_UP to "Up",
        AndroidKeyEvent.KEYCODE_DPAD_DOWN to "Down",
        AndroidKeyEvent.KEYCODE_DPAD_LEFT to "Left",
        AndroidKeyEvent.KEYCODE_DPAD_RIGHT to "Right",
        AndroidKeyEvent.KEYCODE_SPACE to "space",
        AndroidKeyEvent.KEYCODE_F1 to "F1",
        AndroidKeyEvent.KEYCODE_F2 to "F2",
        AndroidKeyEvent.KEYCODE_F3 to "F3",
        AndroidKeyEvent.KEYCODE_F4 to "F4",
        AndroidKeyEvent.KEYCODE_F5 to "F5",
        AndroidKeyEvent.KEYCODE_F6 to "F6",
        AndroidKeyEvent.KEYCODE_F7 to "F7",
        AndroidKeyEvent.KEYCODE_F8 to "F8",
        AndroidKeyEvent.KEYCODE_F9 to "F9",
        AndroidKeyEvent.KEYCODE_F10 to "F10",
        AndroidKeyEvent.KEYCODE_F11 to "F11",
        AndroidKeyEvent.KEYCODE_F12 to "F12",
    )

    private val letterByAndroidCode: Map<Int, String> = mapOf(
        AndroidKeyEvent.KEYCODE_A to "a",
        AndroidKeyEvent.KEYCODE_B to "b",
        AndroidKeyEvent.KEYCODE_C to "c",
        AndroidKeyEvent.KEYCODE_D to "d",
        AndroidKeyEvent.KEYCODE_E to "e",
        AndroidKeyEvent.KEYCODE_F to "f",
        AndroidKeyEvent.KEYCODE_G to "g",
        AndroidKeyEvent.KEYCODE_H to "h",
        AndroidKeyEvent.KEYCODE_I to "i",
        AndroidKeyEvent.KEYCODE_J to "j",
        AndroidKeyEvent.KEYCODE_K to "k",
        AndroidKeyEvent.KEYCODE_L to "l",
        AndroidKeyEvent.KEYCODE_M to "m",
        AndroidKeyEvent.KEYCODE_N to "n",
        AndroidKeyEvent.KEYCODE_O to "o",
        AndroidKeyEvent.KEYCODE_P to "p",
        AndroidKeyEvent.KEYCODE_Q to "q",
        AndroidKeyEvent.KEYCODE_R to "r",
        AndroidKeyEvent.KEYCODE_S to "s",
        AndroidKeyEvent.KEYCODE_T to "t",
        AndroidKeyEvent.KEYCODE_U to "u",
        AndroidKeyEvent.KEYCODE_V to "v",
        AndroidKeyEvent.KEYCODE_W to "w",
        AndroidKeyEvent.KEYCODE_X to "x",
        AndroidKeyEvent.KEYCODE_Y to "y",
        AndroidKeyEvent.KEYCODE_Z to "z",
        AndroidKeyEvent.KEYCODE_0 to "0",
        AndroidKeyEvent.KEYCODE_1 to "1",
        AndroidKeyEvent.KEYCODE_2 to "2",
        AndroidKeyEvent.KEYCODE_3 to "3",
        AndroidKeyEvent.KEYCODE_4 to "4",
        AndroidKeyEvent.KEYCODE_5 to "5",
        AndroidKeyEvent.KEYCODE_6 to "6",
        AndroidKeyEvent.KEYCODE_7 to "7",
        AndroidKeyEvent.KEYCODE_8 to "8",
        AndroidKeyEvent.KEYCODE_9 to "9",
    )

    fun specialKeyName(androidKeyCode: Int): String? = specialByAndroidCode[androidKeyCode]

    fun printableKeyName(androidKeyCode: Int): String? = letterByAndroidCode[androidKeyCode]
}

/**
 * 键盘直连时，判断哪些硬件按键需要走 `kind=key`（而不是交给 IME 生成文本）。
 *
 * - 无修饰键的普通字符、Backspace、Enter 交给 IME 文本 diff（支持中文/输入法组合）；
 * - 方向键、Esc、Tab、Delete、Home/End/PageUp/PageDown、F1~F12 直接发送特殊键；
 * - 带 Ctrl/Alt/Meta 的任意可识别按键发送组合键并消费事件，避免同时输入控制字符。
 */
internal object RemoteHardwareKeyRouter {
    fun comboFor(event: AndroidKeyEvent): String? {
        if (event.action != AndroidKeyEvent.ACTION_DOWN) return null
        val ctrl = event.isCtrlPressed
        val alt = event.isAltPressed
        val meta = event.isMetaPressed
        val shift = event.isShiftPressed
        val commandModifier = ctrl || alt || meta
        val special = RemoteKeyCatalog.specialKeyName(event.keyCode)

        // Backspace 在输入框非空时交给 IME diff；空输入框由 ImeAnchorEditText 的兜底回调处理。
        if (!commandModifier && (event.keyCode == AndroidKeyEvent.KEYCODE_DEL ||
                event.keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
                event.keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            return null
        }

        val keyName = special ?: if (commandModifier) {
            RemoteKeyCatalog.printableKeyName(event.keyCode)
                ?: run {
                    val unicode = event.getUnicodeChar(
                        event.metaState and
                            (AndroidKeyEvent.META_CTRL_ON or AndroidKeyEvent.META_ALT_ON or
                                AndroidKeyEvent.META_META_ON).inv(),
                    )
                    if (unicode in 0x21..0x7E) unicode.toChar().lowercaseChar().toString() else null
                }
        } else {
            null
        } ?: return null

        var modifiers = RemoteModifierState.EMPTY
        if (ctrl) modifiers = modifiers.toggled(RemoteModifier.CTRL)
        if (alt) modifiers = modifiers.toggled(RemoteModifier.ALT)
        if (shift) modifiers = modifiers.toggled(RemoteModifier.SHIFT)
        if (meta) modifiers = modifiers.toggled(RemoteModifier.META)
        return modifiers.combo(keyName)
    }

    /** KeyUp 只负责吞掉对应事件，不重复发送组合键。 */
    fun shouldConsumeKeyUp(event: AndroidKeyEvent): Boolean {
        val ctrl = event.isCtrlPressed
        val alt = event.isAltPressed
        val meta = event.isMetaPressed
        val commandModifier = ctrl || alt || meta
        val special = RemoteKeyCatalog.specialKeyName(event.keyCode)
        if (!commandModifier && (event.keyCode == AndroidKeyEvent.KEYCODE_DEL ||
                event.keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
                event.keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            return false
        }
        return special != null || (commandModifier && RemoteKeyCatalog.printableKeyName(event.keyCode) != null)
    }
}

internal data class EncodedPointerInput(
    val json: JsonObject,
    val coalesce: Boolean,
)

internal object RemoteInputEncoder {
    fun encodePointer(
        kind: RemoteScreenKind,
        event: RemotePointerEvent,
        screenW: Int,
        screenH: Int,
    ): EncodedPointerInput {
        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        return when (kind) {
            RemoteScreenKind.HOST -> encodeHost(event, sw, sh)
            RemoteScreenKind.BOT -> encodeBot(event, sw, sh)
        }
    }

    fun encodeKey(combo: String): JsonObject = buildJsonObject {
        put("kind", "key")
        put("combo", combo)
    }

    fun encodeText(text: String): JsonObject = buildJsonObject {
        put("kind", "type")
        put("text", text)
    }

    private fun encodeHost(event: RemotePointerEvent, sw: Float, sh: Float): EncodedPointerInput {
        fun nx() = (event.x / sw).toDouble().coerceIn(0.0, 1.0)
        fun ny() = (event.y / sh).toDouble().coerceIn(0.0, 1.0)
        return when (event) {
            is RemotePointerEvent.Move -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "move")
                    put("x", nx())
                    put("y", ny())
                },
                coalesce = true,
            )
            is RemotePointerEvent.Click -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "click")
                    put("x", nx())
                    put("y", ny())
                    put("button", event.button.wireCode)
                    if (event.double) put("double", true)
                },
                coalesce = false,
            )
            is RemotePointerEvent.Down -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "down")
                    put("x", nx())
                    put("y", ny())
                    put("button", event.button.wireCode)
                },
                coalesce = false,
            )
            is RemotePointerEvent.Up -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "up")
                    put("x", nx())
                    put("y", ny())
                    put("button", event.button.wireCode)
                },
                coalesce = false,
            )
            is RemotePointerEvent.Wheel -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "wheel")
                    put("x", nx())
                    put("y", ny())
                    put("deltaY", event.deltaY)
                },
                coalesce = false,
            )
        }
    }

    private fun encodeBot(event: RemotePointerEvent, sw: Float, sh: Float): EncodedPointerInput {
        fun px() = event.x.roundToInt().coerceIn(0, (sw.roundToInt() - 1).coerceAtLeast(0))
        fun py() = event.y.roundToInt().coerceIn(0, (sh.roundToInt() - 1).coerceAtLeast(0))
        return when (event) {
            is RemotePointerEvent.Move -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "move")
                    put("x", px())
                    put("y", py())
                },
                coalesce = true,
            )
            is RemotePointerEvent.Click -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", if (event.double) "dblclick" else "click")
                    put("x", px())
                    put("y", py())
                    put("button", event.button.wireCode)
                },
                coalesce = false,
            )
            is RemotePointerEvent.Down -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "mousedown")
                    put("x", px())
                    put("y", py())
                    put("button", event.button.wireCode)
                },
                coalesce = false,
            )
            is RemotePointerEvent.Up -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "mouseup")
                    put("x", px())
                    put("y", py())
                    put("button", event.button.wireCode)
                },
                coalesce = false,
            )
            is RemotePointerEvent.Wheel -> EncodedPointerInput(
                buildJsonObject {
                    put("kind", "scroll")
                    put("x", px())
                    put("y", py())
                    put("clicks", event.deltaY)
                },
                coalesce = false,
            )
        }
    }
}

/**
 * 统一输入出口：标准模式与 BOT 模式共用同一套事件构造与发送策略。
 * [send] 的第二个参数表示该事件是否允许被后续 move 覆盖（仅指针位移为 true）。
 */
internal class RemoteScreenInputSession(
    private val kind: RemoteScreenKind,
    private val send: (JsonObject, Boolean) -> Unit,
) {
    fun pointer(event: RemotePointerEvent, screenW: Int, screenH: Int) {
        val encoded = RemoteInputEncoder.encodePointer(kind, event, screenW, screenH)
        send(encoded.json, encoded.coalesce)
    }

    fun key(combo: String) {
        if (combo.isBlank()) return
        send(RemoteInputEncoder.encodeKey(combo), false)
    }

    fun text(text: String) {
        if (text.isEmpty()) return
        send(RemoteInputEncoder.encodeText(text), false)
    }
}

/** 远端宿主机操作系统分类，用于自适应「显示所有窗口」「显示桌面」等快捷操作。 */
internal enum class RemoteHostOs(
    val storageValue: String,
    val displayName: String,
    val shortLabel: String,
) {
    AUTO("auto", "自动识别", "自动"),
    WINDOWS("windows", "Windows", "Win"),
    MACOS("macos", "macOS", "mac"),
    LINUX("linux", "Linux", "Linux");

    companion object {
        fun fromStorage(raw: String?): RemoteHostOs =
            entries.firstOrNull { it.storageValue.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

/** 跨平台系统快捷键集合（线上仍使用统一 X11 keysym 组合）。 */
internal data class RemoteHostShortcutSet(
    val os: RemoteHostOs,
    val showAllWindowsCombo: String,
    val showAllWindowsLabel: String,
    val showDesktopCombo: String,
    val showDesktopLabel: String,
)

/**
 * 宿主机系统识别与快捷键自适应：
 * - Windows：任务视图 `Win + Tab` (`super+Tab`)、显示桌面 `Win + D` (`super+d`)；
 * - macOS：调度中心 `Ctrl + ↑` (`ctrl+Up`)、显示桌面 `F11` (`F11`)；
 * - Linux：活动总览 `Super` (`Super_L`)、显示桌面 `Ctrl + Alt + D` (`ctrl+alt+d`)；
 *   （覆盖 GNOME / Ubuntu / Debian / Fedora / MATE / Cinnamon / XFCE 等主流桌面默认键位）
 */
internal object RemoteHostShortcuts {
    private val WINDOWS_PATH_REGEX = Regex("""^[A-Za-z]:[\\/]""")

    /** 识别宿主机 OS；综合 platform、hello_ack.backend 与 hostHome，未识别时回退 [RemoteHostOs.WINDOWS]。 */
    fun detectOs(
        platform: String?,
        hostHome: String? = null,
        backend: String? = null,
    ): RemoteHostOs {
        val p = platform.orEmpty().trim().lowercase()
        when {
            // 必须先判 darwin，避免 "darwin" 误命中 "win" 子串。
            p.contains("darwin") || p.contains("mac") || p.contains("osx") -> return RemoteHostOs.MACOS
            p.contains("linux") || p.contains("ubuntu") || p.contains("debian") ||
                p.contains("fedora") || p.contains("arch") || p.contains("centos") ||
                p.contains("unix") || p.contains("freebsd") || p.contains("bsd") -> return RemoteHostOs.LINUX
            p.contains("win") || p.contains("cygwin") || p.contains("mingw") -> return RemoteHostOs.WINDOWS
        }
        val b = backend.orEmpty().trim().lowercase()
        when {
            b.contains("x11") || b.contains("wayland") || b.contains("linux") -> return RemoteHostOs.LINUX
            b.contains("darwin") || b.contains("macos") || b.contains("avfoundation") || b.contains("screencapturekit") -> return RemoteHostOs.MACOS
            b.contains("dxgi") || b.contains("gdigrab") || b.contains("win") -> return RemoteHostOs.WINDOWS
        }
        val home = hostHome.orEmpty().trim()
        when {
            home.startsWith("/Users/") || home.equals("/Users", ignoreCase = true) -> return RemoteHostOs.MACOS
            WINDOWS_PATH_REGEX.containsMatchIn(home) || home.startsWith("""\\""") -> return RemoteHostOs.WINDOWS
            home.startsWith("/home/") || home == "/root" || home.startsWith("/root/") -> return RemoteHostOs.LINUX
        }
        return RemoteHostOs.WINDOWS
    }

    /** 综合用户手动覆盖与自动识别结果。 */
    fun resolveOs(
        override: RemoteHostOs,
        platform: String?,
        hostHome: String? = null,
    ): RemoteHostOs = if (override == RemoteHostOs.AUTO) {
        detectOs(platform, hostHome)
    } else {
        override
    }

    fun forOs(os: RemoteHostOs): RemoteHostShortcutSet = when (os) {
        RemoteHostOs.MACOS -> RemoteHostShortcutSet(
            os = RemoteHostOs.MACOS,
            showAllWindowsCombo = "ctrl+Up",
            showAllWindowsLabel = "Ctrl + ↑",
            showDesktopCombo = "F11",
            showDesktopLabel = "F11",
        )
        RemoteHostOs.LINUX -> RemoteHostShortcutSet(
            os = RemoteHostOs.LINUX,
            showAllWindowsCombo = "Super_L",
            showAllWindowsLabel = "Super",
            showDesktopCombo = "ctrl+alt+d",
            showDesktopLabel = "Ctrl + Alt + D",
        )
        RemoteHostOs.WINDOWS, RemoteHostOs.AUTO -> RemoteHostShortcutSet(
            os = RemoteHostOs.WINDOWS,
            showAllWindowsCombo = "super+Tab",
            showAllWindowsLabel = "Win + Tab",
            showDesktopCombo = "super+d",
            showDesktopLabel = "Win + D",
        )
    }
}
