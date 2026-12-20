package com.dsh.remote.gateway

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Surface
import com.dsh.remote.net.E2eSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 旧版 dsh-quay-bot 的「物理主屏幕」流实现。
 *
 * 旧插件没有 host-screen 接口，只有 screen/ws (DSH1 增量帧)。
 * 这里复用 [ScreenWsStream] 接收 DSH1 帧，用 [Dsh1.Compositor] 合成 Bitmap，再把整帧
 * 绘制到 [HostScreenSidebar] 提供的 TextureView Surface 上；输入走 ScreenWsStream 的
 * 单飞队列。这样新版 App 在旧插件上也能显示并操作物理主屏幕。
 */
internal class LegacyHostScreenStream(
    client: okhttp3.OkHttpClient,
    wsUrl: String,
    headers: Map<String, String>,
    e2eSession: E2eSession?,
    private val onStateChange: (HostScreenStreamState) -> Unit,
) : HostScreenStream {
    private val closed = AtomicBoolean(false)
    @Volatile private var surface: Surface? = null
    @Volatile private var compositor: Dsh1.Compositor? = null
    @Volatile private var connected = false
    private val paint = Paint().apply { isFilterBitmap = false }

    private val screenWs = ScreenWsStream(
        client = client,
        wsUrl = wsUrl,
        headers = headers,
        onFrame = { frame -> onFrame(frame) },
        onState = { open -> onConnected(open) },
        onError = { msg -> onError(msg) },
        e2eSession = e2eSession,
    )

    init {
        screenWs.connect()
    }

    private fun updateState(transform: HostScreenStreamState.() -> HostScreenStreamState) {
        onStateChange(HostScreenStreamState().copy(connected = connected, codecName = "dsh1").let(transform))
    }

    /** 接收一帧 DSH1：合成到 Bitmap 并绘制到 Surface。由外部帧回调驱动。 */
    fun onFrame(frame: Dsh1.Frame) {
        if (closed.get()) return
        val comp = compositor ?: Dsh1.Compositor(frame.width, frame.height).also { compositor = it }
        val bitmap: Bitmap = try {
            comp.compose(frame)
        } catch (_: Throwable) {
            return
        }
        val s = surface ?: return
        runCatching {
            val canvas: Canvas? = s.lockCanvas(null)
            if (canvas != null) {
                try {
                    val dst = android.graphics.Rect(0, 0, canvas.width.coerceAtLeast(1), canvas.height.coerceAtLeast(1))
                    canvas.drawBitmap(bitmap, null, dst, paint)
                } finally {
                    s.unlockCanvasAndPost(canvas)
                }
            }
        }
        if (!connected) {
            connected = true
            updateState { copy(connected = true, codecName = "dsh1") }
        }
    }

    fun onConnected(open: Boolean) {
        connected = open
        updateState { copy(connected = open) }
    }

    fun onError(message: String) {
        updateState { copy(errorMessage = message) }
    }

    override fun isUsable(): Boolean = !closed.get()

    override fun attachSurface(surface: Surface?) {
        this.surface = surface
    }

    override fun detachSurface(surface: Surface) {
        if (this.surface === surface) this.surface = null
    }

    override fun requestTakeover(force: Boolean) {
        // 旧插件用 screen.takeover 命令，由 VM 层在 legacy 分支直接调用；
        // 这里保留空实现以满足接口，避免误发新版 CTRL_JSON 到旧网关。
    }

    override fun releaseTakeover() = Unit

    override fun dismissConflict() = Unit

    override fun sendInput(input: JsonObject, overwriteMove: Boolean) {
        // 旧网关的 DSH1 输入直接是 {type,x,y,...}，不带 host-screen 的 "type":"input" 包裹。
        val raw = buildJsonObject {
            input.forEach { (k, v) -> put(k, v) }
        }.toString()
        screenWs.sendRaw(raw, overwriteMove)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        screenWs.close()
    }
}
