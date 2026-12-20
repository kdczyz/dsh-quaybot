package com.dsh.remote.ui.screens.chat

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

class RemoteHostShortcutsTest {

    @Test
    fun `detects windows macos and linux from platform strings`() {
        assertEquals(RemoteHostOs.WINDOWS, RemoteHostShortcuts.detectOs("win32"))
        assertEquals(RemoteHostOs.WINDOWS, RemoteHostShortcuts.detectOs("Windows 11"))
        assertEquals(RemoteHostOs.MACOS, RemoteHostShortcuts.detectOs("darwin"))
        assertEquals(RemoteHostOs.MACOS, RemoteHostShortcuts.detectOs("macOS"))
        assertEquals(RemoteHostOs.LINUX, RemoteHostShortcuts.detectOs("linux"))
        assertEquals(RemoteHostOs.LINUX, RemoteHostShortcuts.detectOs("Ubuntu 24.04"))
        assertEquals(RemoteHostOs.LINUX, RemoteHostShortcuts.detectOs("freebsd"))
    }

    @Test
    fun `falls back to backend and hostHome heuristics when platform is blank`() {
        assertEquals(RemoteHostOs.LINUX, RemoteHostShortcuts.detectOs("", "", "x11-xdamage-shm"))
        assertEquals(RemoteHostOs.MACOS, RemoteHostShortcuts.detectOs("", "", "node-ffmpeg-darwin"))
        assertEquals(RemoteHostOs.WINDOWS, RemoteHostShortcuts.detectOs("", "", "dxgi"))
        assertEquals(RemoteHostOs.WINDOWS, RemoteHostShortcuts.detectOs("", """C:\Users\alice"""))
        assertEquals(RemoteHostOs.WINDOWS, RemoteHostShortcuts.detectOs(null, """\\server\share"""))
        assertEquals(RemoteHostOs.MACOS, RemoteHostShortcuts.detectOs("", "/Users/alice"))
        assertEquals(RemoteHostOs.LINUX, RemoteHostShortcuts.detectOs("", "/home/alice"))
        assertEquals(RemoteHostOs.LINUX, RemoteHostShortcuts.detectOs("", "/root"))
        assertEquals(RemoteHostOs.WINDOWS, RemoteHostShortcuts.detectOs("", ""))
    }

    @Test
    fun `manual override takes precedence over auto detection`() {
        assertEquals(
            RemoteHostOs.MACOS,
            RemoteHostShortcuts.resolveOs(RemoteHostOs.MACOS, "win32", """C:\Users\alice"""),
        )
        assertEquals(
            RemoteHostOs.LINUX,
            RemoteHostShortcuts.resolveOs(RemoteHostOs.AUTO, "linux", "/home/alice"),
        )
    }

    @Test
    fun `shortcuts adapt per operating system`() {
        val win = RemoteHostShortcuts.forOs(RemoteHostOs.WINDOWS)
        assertEquals("super+Tab", win.showAllWindowsCombo)
        assertEquals("super+d", win.showDesktopCombo)

        val mac = RemoteHostShortcuts.forOs(RemoteHostOs.MACOS)
        assertEquals("ctrl+Up", mac.showAllWindowsCombo)
        assertEquals("F11", mac.showDesktopCombo)

        val linux = RemoteHostShortcuts.forOs(RemoteHostOs.LINUX)
        assertEquals("Super_L", linux.showAllWindowsCombo)
        assertEquals("ctrl+alt+d", linux.showDesktopCombo)
    }

    @Test
    fun `landscape dock order is the exact reverse mirror of portrait dock order`() {
        assertEquals(
            listOf(
                HostScreenDockAction.ALL_WINDOWS,
                HostScreenDockAction.SHOW_DESKTOP,
                HostScreenDockAction.KEYBOARD,
                HostScreenDockAction.ACTIONS,
            ),
            HostScreenDockAction.PORTRAIT_ORDER,
        )
        assertEquals(
            HostScreenDockAction.PORTRAIT_ORDER.reversed(),
            HostScreenDockAction.LANDSCAPE_ORDER,
        )
    }
}

class RemoteScreenGestureLogicTest {

    @Test
    fun `drag slop checks displacement from down point`() {
        val start = Offset(100f, 100f)
        assertFalse(isBeyondDragSlop(start, Offset(108f, 106f), slopPx = 14f))
        assertTrue(isBeyondDragSlop(start, Offset(115f, 100f), slopPx = 14f))
        assertTrue(isBeyondDragSlop(start, Offset(100f, 115f), slopPx = 14f))
    }

    @Test
    fun `click sequence always emits move before click for right and left buttons`() {
        val rightSeq = pointerClickSequence(RemoteMouseButton.RIGHT, 320f, 240f)
        assertEquals(
            listOf(
                RemotePointerEvent.Move(320f, 240f),
                RemotePointerEvent.Click(RemoteMouseButton.RIGHT, 320f, 240f, double = false),
            ),
            rightSeq,
        )

        val dblLeftSeq = pointerClickSequence(RemoteMouseButton.LEFT, 100f, 200f, double = true)
        assertEquals(
            listOf(
                RemotePointerEvent.Move(100f, 200f),
                RemotePointerEvent.Click(RemoteMouseButton.LEFT, 100f, 200f, double = true),
            ),
            dblLeftSeq,
        )
    }

    @Test
    fun `drag start sequence moves to down point presses button and moves to current point`() {
        val seq = pointerDragStartSequence(RemoteMouseButton.LEFT, 10f, 20f, 50f, 60f)
        assertEquals(
            listOf(
                RemotePointerEvent.Move(10f, 20f),
                RemotePointerEvent.Down(RemoteMouseButton.LEFT, 10f, 20f),
                RemotePointerEvent.Move(50f, 60f),
            ),
            seq,
        )

        val samePoint = pointerDragStartSequence(RemoteMouseButton.LEFT, 10f, 20f, 10f, 20f)
        assertEquals(
            listOf(
                RemotePointerEvent.Move(10f, 20f),
                RemotePointerEvent.Down(RemoteMouseButton.LEFT, 10f, 20f),
            ),
            samePoint,
        )
    }

    @Test
    fun `forceReleaseDrag emits exactly one matching Up event and clears state`() {
        val state = RemoteScreenInteractionState(1920, 1080, 0f, 0f)
        val emitted = mutableListOf<RemotePointerEvent>()

        state.beginDrag(RemoteMouseButton.LEFT, 100f, 200f)
        state.updateDrag(420f, 520f)
        state.pointerVisual = PointerVisualState.DRAGGING
        state.touchPoint = Offset(50f, 60f)

        state.forceReleaseDrag { emitted += it }
        state.forceReleaseDrag { emitted += it }

        assertEquals(
            listOf(RemotePointerEvent.Up(RemoteMouseButton.LEFT, 420f, 520f)),
            emitted,
        )
        assertNull(state.activeDragButton)
        assertEquals(PointerVisualState.IDLE, state.pointerVisual)
        assertNull(state.touchPoint)
    }

    @Test
    fun `clearDragState resets drag tracking without emitting Up`() {
        val state = RemoteScreenInteractionState(1920, 1080, 0f, 0f)
        val emitted = mutableListOf<RemotePointerEvent>()
        state.beginDrag(RemoteMouseButton.LEFT, 10f, 20f)
        state.clearDragState()
        state.forceReleaseDrag { emitted += it }
        assertTrue(emitted.isEmpty())
        assertNull(state.activeDragButton)
    }

    @Test
    fun `linux gesture profile uses atomic server click with backup drag release and smooth wheel`() {
        val linux = RemoteScreenGestureConfig.forHostOs(RemoteHostOs.LINUX)
        assertFalse(linux.splitClickIntoDownUp)
        assertTrue(linux.sendBackupDragRelease)
        assertEquals(1, linux.scrollStepUnit)
        assertTrue(linux.dragSlopPx >= 18f)
        assertTrue(linux.moveThrottleMs >= 20L)

        val win = RemoteScreenGestureConfig.forHostOs(RemoteHostOs.WINDOWS)
        assertFalse(win.splitClickIntoDownUp)
        assertFalse(win.sendBackupDragRelease)
    }

    @Test
    fun `split click sequence emits move then explicit down-up pairs for linux x11`() {
        val rightSeq = pointerClickSequence(
            RemoteMouseButton.RIGHT, 200f, 300f, double = false, splitIntoDownUp = true,
        )
        assertEquals(
            listOf(
                RemotePointerEvent.Move(200f, 300f),
                RemotePointerEvent.Down(RemoteMouseButton.RIGHT, 200f, 300f),
                RemotePointerEvent.Up(RemoteMouseButton.RIGHT, 200f, 300f),
            ),
            rightSeq,
        )

        val dblLeftSeq = pointerClickSequence(
            RemoteMouseButton.LEFT, 120f, 240f, double = true, splitIntoDownUp = true,
        )
        assertEquals(
            listOf(
                RemotePointerEvent.Move(120f, 240f),
                RemotePointerEvent.Down(RemoteMouseButton.LEFT, 120f, 240f),
                RemotePointerEvent.Up(RemoteMouseButton.LEFT, 120f, 240f),
                RemotePointerEvent.Down(RemoteMouseButton.LEFT, 120f, 240f),
                RemotePointerEvent.Up(RemoteMouseButton.LEFT, 120f, 240f),
            ),
            dblLeftSeq,
        )
    }

    @Test
    fun `gesture epoch increments monotonically to invalidate stale backup releases`() {
        val state = RemoteScreenInteractionState(1920, 1080, 0f, 0f)
        val e1 = state.nextGestureEpoch()
        val e2 = state.nextGestureEpoch()
        assertTrue(e2 > e1)
        assertEquals(e2, state.gestureEpoch)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RemoteHostOsStoreTest {

    @Test
    fun `persists os override independently per host`() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals(RemoteHostOs.AUTO, RemoteHostOsStore.load(ctx, "h1"))
        RemoteHostOsStore.save(ctx, "h1", RemoteHostOs.MACOS)
        RemoteHostOsStore.save(ctx, "h2", RemoteHostOs.LINUX)
        assertEquals(RemoteHostOs.MACOS, RemoteHostOsStore.load(ctx, "h1"))
        assertEquals(RemoteHostOs.LINUX, RemoteHostOsStore.load(ctx, "h2"))
        assertEquals(RemoteHostOs.AUTO, RemoteHostOsStore.load(ctx, "h3"))
    }
}
