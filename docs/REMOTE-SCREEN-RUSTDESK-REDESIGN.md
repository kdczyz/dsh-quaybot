# 远程屏幕连接重构方案（参考 RustDesk）

> 适用范围：`Quay` 的 **标准模式（物理主屏 / 宿主机桌面）** 与 **BOT 模式（隔离虚拟屏）**。  
> 核心目标：统一两套远程屏幕的传输抽象、键鼠映射、键盘直连与缩放/平移数学模型，交互语义对齐 RustDesk 移动端，同时保持与现有 `dsh-quay-bot` 网关协议兼容。

---

## 1. 参考 RustDesk 的哪些设计

RustDesk 的远程桌面链路可以拆成四层：

| 层 | RustDesk 做法 | 本项目对应 |
|---|---|---|
| 连接发现 | Rendezvous 服务器登记 ID/公钥，客户端交换地址与能力 | DSH 网关 / QuayRemote 中转 / SSH 隧道 / 局域网直连；连接入口由 `BotModeClient` 统一解析 |
| 传输通道 | 优先直连（TCP 打洞），失败回退 Relay；一条加密连接复用视频、控制、键鼠、剪贴板 | 一条 WSS 连接复用画面下行与输入上行；E2EE 模式下封装进 `/__dsh/ws` 密文隧道，QuayRemote 仅做盲转发 |
| 视频通道 | 采集端按能力协商 H.264/H.265/VP8/VP9 等编码，关键帧 + 增量帧，静止不编码，码率自适应；光标形状与位置独立下发 | 标准模式 `DSHV`（四编码 + 熔断降级 + MediaCodec）；BOT 模式 `DSH1`（32×32 脏块 WebP + 三缓冲合成） |
| 输入与交互 | 鼠标移动/按键/滚轮、键盘按键码 + 修饰位、文本输入；移动端触控/虚拟指针两套映射；本地渲染缩放，坐标反算到远端 | 共享 `RemotePointerEvent` / `RemoteScreenInputSession` / `RemoteScreenInteractionState`；`kind=move/click/down/up/wheel/scroll/key/type` 编码适配两套后端 |

与 RustDesk 的差异是有意为之：

- 浏览器、Android 与网关之间只能稳定走 HTTP/WebSocket（Cloudflare Tunnel 等不支持 UDP），因此不做 UDP 打洞，而用「WSS 直连 / E2EE 隧道 / SSH 转发 / QuayRemote 中继」覆盖 NAT 场景；
- 键盘沿用服务端 XTest / CGEvent / SendInput 已支持的 **keysym 组合**（如 `ctrl+shift+c`、`Prior`、`BackSpace`），暂不引入原始扫描码 down/up 通道；IME 文本走 `kind=type`，特殊键与硬件组合键走 `kind=key`；
- 标准模式与 BOT 模式后端协议不同，因此保留 `DSHV` 与 `DSH1` 两种线格式，只在客户端统一事件模型与交互状态机。

---

## 2. 两种远程屏幕模式

| 维度 | 标准模式（物理主屏） | BOT 模式（虚拟屏） |
|---|---|---|
| 入口 | `HostScreenWsStream` / `HostScreenDecoder` / `HostScreenSidebar` | `ScreenWsStream` / `Dsh1.Compositor` / `BotVirtualScreenSidebar` |
| 传输协议 | `DSHV` 二进制帧（16B 头 + 负载） | `DSH1` 二进制增量瓦片帧（`"DSH1"` + 头长 + JSON 头 + 瓦片负载） |
| 画面编码 | H.265 / H.264 / VP9 / VP8，硬件优先，四编码熔断降级 | 32×32 脏块 WebP（`fmt=webp`），只传变化块 |
| 渲染 | MediaCodec → TextureView Surface；解码帧直接上屏 | Bitmap 解码 + RGB_565 三缓冲合成 + Canvas 重采样绘制 |
| 光标 | 服务端独立下发 `CURSOR_SHAPE` / `CURSOR_POS`，客户端本地叠加绘制 | 服务端帧元信息携带指针坐标；客户端本地叠加绘制 |
| 输入坐标 | 归一化 `[0,1]` | 远端屏幕像素 `[0,width-1] × [0,height-1]` |
| 输入线上格式 | `type=input` + `kind=move/down/up/click/wheel/key/type` | `kind=move/mousedown/mouseup/click/dblclick/scroll/key/type` |
| 控制权 | 接管写锁（`takeover` / `release`，冲突 `409` / `force`） | 人类接管态（`HUMAN_TAKEOVER`），人机互斥锁 |
| 传输路径 | `wss://<gateway>/botmode/api/host-screen/ws`；经 `E2eWebSocket` 或 SSH 隧道/QuayRemote 转发 | `wss://<gateway>/ws/screens/<bot>/stream?bin=1&fmt=webp` 或 `/botmode/api/screen/ws`；同样支持 E2EE / SSH / 中转 |

### 2.1 标准模式传输：`DSHV`

```
[4B "DSHV"][1B ver=1][1B msgType][2B flags LE][4B seq LE][4B payloadLen LE][payload]
```

| msgType | 名称 | 负载 |
|---|---|---|
| `0x01` | `VIDEO_FRAME` | `[1B codecId][1B frameFlags][2B reserved][4B ptsMs] + 裸码流`；`codecId: 1=H264, 2=H265, 3=VP8, 4=VP9`；`frameFlags bit0=keyframe, bit1=hasConfig` |
| `0x02` | `CURSOR_SHAPE` | `[8B cursorId][2B w][2B h][2B hx][2B hy][1B fmt=0 rgba8][3B reserved] + RGBA8` |
| `0x03` | `CURSOR_POS` | `[4B float32 x][4B float32 y][4B seq][1B visible]`，`x/y` 归一化 |
| `0x10` | `CTRL_JSON` | UTF-8 JSON：`hello` / `hello_ack` / `codec_switch` / `takeover` / `takeover_state` / `takeover_denied` / `takeover_required` / `stream_pause` / `request_keyframe` / `decode_error` / `input` |

连接与协商流程：

1. 客户端建立 WebSocket（直连 WSS 或 `E2eWebSocket` 密文桥）。
2. 客户端发送 `hello {codecs:[...]}`，声明 `MediaCodecList` 探测到的硬解/软解档位（如 `h265_hw`、`h264_hw`、`h264_sw`）。
3. 服务端返回 `hello_ack {width,height,fps,backend}`，随后下发 `codec_switch {profile,codec,hw,width,height,fps}` 与首个关键帧。
4. 客户端 `HostScreenDecoder` 按 `codec_switch` 重建 `MediaCodec`；解码异常上报 `decode_error` 触发服务端熔断降级；请求关键帧发送 `request_keyframe`。
5. 侧栏关闭或切换标签时不再断开连接，而是发送 `stream_pause {paused:true}` 暂停视频帧；重新打开时发送 `paused:false`，服务端补发关键帧，实现暖连接恢复。
6. 写锁：`takeover {label,force}` 获取控制权；`release` 交还；无写锁时服务端忽略 `input` 并回 `takeover_required`。

背压策略：

- 客户端帧队列容量 4，解析为单消费者串行泵；队列满时丢弃当前帧并限频（500ms）请求 `request_keyframe`，避免帧间编码丢帧后长期花屏；
- 输入上行使用 `RemoteInputPump`：移动事件覆盖合并、离散事件严格保序、单飞发送（12ms 间隔）。

### 2.2 BOT 模式传输：`DSH1`

```
"DSH1" | uint32 LE headerLen | header JSON | tiles...
header: {type, seq, full, w, h, mime, ts, tiles:[{x,y,w,h,o,l}]}
心跳: "DSHK" + 4 字节
```

- 服务端只推送发生变化的 32×32 脏块；客户端 `Dsh1.Compositor` 三缓冲合成（RGB_565），脏块帧必须继承上一帧完整画面，避免残影；
- 有界队列容量 2 + 读线程阻塞背压；连续 3 次瓦片解码不全则断开重连；单次解码失败发送 `{"type":"keyframe"}` 请求整帧；
- 输入与画面共用同一条 WebSocket，收到输入后服务端立即回帧；上行同样使用 `RemoteInputPump`；
- 人类接管态由 BOT 网关锁保证，输入只在 `HUMAN_TAKEOVER` 下生效。

### 2.3 传输方式选择（对齐 RustDesk 的直连/中继思路）

| 场景 | 方式 | 说明 |
|---|---|---|
| 局域网 / 反向代理 TLS | 直连 WSS | `BotModeClient` 解析主机地址，直接 `wss://host/...`；Cookie / Host fence 鉴权 |
| 公网自建网关 | E2EE WSS | `E2eWebSocket` 将画面流与输入流封装进 `/__dsh/ws`，AES-256-GCM 密文帧，网关盲转发 |
| SSH 主机 | SSH 本地端口转发 | `streamUrlProvider` 返回隧道内 `ws://127.0.0.1:<port>/...`，不暴露公网端口 |
| QuayRemote 中转 | Relay 盲转发 | 复用现有中转连接，不在客户端新增协议栈 |
| 公网直连失败 | 重连 + 回退网关路径 | 入口解析由连接配置决定；失败时保留错误状态并允许重新打开 |

---

## 3. 统一输入协议与键鼠映射

### 3.1 共享事件模型

`RemoteScreenProtocol.kt` 定义与平台无关的输入事件：

```kotlin
sealed interface RemotePointerEvent {
    val x: Float; val y: Float   // 远端屏幕像素
    data class Move(x, y)
    data class Click(button, x, y, double)
    data class Down(button, x, y)
    data class Up(button, x, y)
    data class Wheel(x, y, deltaY)  // deltaY > 0 = 滚轮向下
}
```

`RemoteScreenInputSession` 根据通道编码：

| 事件 | 标准模式（HOST） | BOT 模式（BOT） |
|---|---|---|
| `Move` | `{"kind":"move","x":0..1,"y":0..1}` | `{"kind":"move","x":px,"y":px}` |
| `Click(double=false)` | `{"kind":"click","x":..,"y":..,"button":1/2/3}` | `{"kind":"click","x":px,"y":px,"button":..}` |
| `Click(double=true)` | `{"kind":"click",...,"double":true}` | `{"kind":"dblclick",...}` |
| `Down` | `{"kind":"down",...}` | `{"kind":"mousedown",...}` |
| `Up` | `{"kind":"up",...}` | `{"kind":"mouseup",...}` |
| `Wheel(deltaY)` | `{"kind":"wheel",...,"deltaY":n}` | `{"kind":"scroll",...,"clicks":n}` |
| 键盘 | `{"kind":"key","combo":"ctrl+shift+c"}` | 同左 |
| 文本 | `{"kind":"type","text":"..."}` | 同左 |

鼠标按键编号沿用 X11：`1=左键, 2=中键, 3=右键`。

### 3.2 手势映射（RustDesk 移动端语义）

`RemoteScreenInteraction.kt` 的 `Modifier.remoteScreenGestures` 被两种模式共用：

| 手势 | 触控模式（TOUCH） | 虚拟指针模式（POINTER） |
|---|---|---|
| 单指轻点 | 落点左键单击 | 当前指针左键单击 |
| 快速双击 | 左键双击 | 左键双击 |
| 长按（触控 420ms / 指针 320ms） | 落点右键单击 | 进入右键待发态；松手右键，滑动转拖拽 |
| 单指按住滑动 | 从落点开始左键拖拽（按下 → 移动 → 松开） | 相对移动指针（0.5× 基准，随 zoom 自适应变慢），放大时边缘自动推镜头 |
| 长按后滑动（指针） | — | 左键拖拽 |
| 双指上下滑 | 滚轮（上滑 = 向下滚，`deltaY>0`） | 滚轮（在指针位置） |
| 双指捏合 | 以双指质心为锚点缩放，1.0×–4.0× | 同左 |
| 未接管 | 仅允许缩放与放大后的平移浏览，点击给只读提示 | 同左 |

关键不变量：

- 双指手势开始前若处于拖拽态，先补发 `Up`，避免远端鼠标键卡住；
- 双指抬起一根后忽略剩余单指，避免误触发点击/漂移；
- 长按计时器错过时，抬手按长按时长兜底补发右键；
- 所有事件坐标在触控层统一为远端像素，再按模式编码，避免两套 UI 各算一套坐标。

### 3.3 键盘直连

键盘输入分三条路径：

1. **软键盘 / 中文输入法**：`ImeAnchorEditText` 只处理已上屏文本（组合区拼音不上送），按公共前缀 diff：
   - 删除 N 个字符 → N 次 `BackSpace`；
   - 新增文本 → `kind=type`；
   - 换行 → `Return`。
2. **硬件键盘特殊键 / 组合键**：`RemoteHardwareKeyRouter` 拦截：
   - 方向键、Esc、Tab、Delete、Insert、Home、End、PageUp、PageDown、F1–F12；
   - 带 Ctrl / Alt / Meta 的任意可识别键（字母、数字、可打印 ASCII）；
   - 无修饰的 Backspace / Enter 仍交给 IME 文本 diff，避免重复输入。
3. **快捷条芯片**：`RemoteKeyToolbar` 提供 Esc、Tab、Ctrl、Alt、Shift、方向键、回车、退格、Del、Home、End、PgUp、PgDn；修饰键可多选、一次性生效，点任意主键后自动清空。

Android KeyEvent → 服务端 keysym 名称映射（`RemoteKeyCatalog`）：

| Android KeyEvent | 发送名称 |
|---|---|
| `KEYCODE_ESCAPE` | `Escape` |
| `KEYCODE_TAB` | `Tab` |
| `KEYCODE_ENTER` / `NUMPAD_ENTER` | `Return` |
| `KEYCODE_DEL` | `BackSpace` |
| `KEYCODE_FORWARD_DEL` | `Delete` |
| `KEYCODE_INSERT` | `Insert` |
| `KEYCODE_MOVE_HOME` / `MOVE_END` | `Home` / `End` |
| `KEYCODE_PAGE_UP` / `PAGE_DOWN` | `Prior` / `Next` |
| `KEYCODE_DPAD_*` | `Up` / `Down` / `Left` / `Right` |
| `KEYCODE_SPACE` | `space` |
| `KEYCODE_F1`–`F12` | `F1`–`F12` |
| `KEYCODE_A`–`Z` / `0`–`9` | 小写字母 / 数字（用于组合键主键） |

组合键顺序固定为 `ctrl → alt → shift → super → 主键`，例如 `ctrl+alt+shift+super+c`。

---

## 4. 屏幕缩放与坐标反算

两种模式共用 `VirtualScreenCameraMath` 与 `RemoteScreenInteractionState`：

- **基础适配**：`baseScale = min(viewportW / screenW, viewportH / screenH)`，宽高使用同一系数，黑边由外层黑底填充，不拉伸；
- **缩放**：`zoom ∈ [1.0, 4.0]`；`drawW = screenW × baseScale × zoom`，`drawH` 同理；
- **平移边界**：`maxPanX = max(0, (drawW - viewportW) / 2)`，`maxPanY` 同理；`left = (viewportW - drawW)/2 + panX`，`top` 同理；
- **视口 ↔ 远端**：
  - `viewportX = left + (cursorX / screenW) × drawW`
  - `cursorX = ((viewportX - left) / drawW) × screenW`，钳制在 `[0, screenW-1]`
- **双指捏合锚点**：`newZoom = clamp(oldZoom × factor)`，`scaleRatio = newZoom / oldZoom`，
  `newPanX = oldPanX × scaleRatio + (centroidX - viewportW/2) × (1 - scaleRatio) + ΔcentroidX`，Y 同理，再钳制边界；保证双指中心下的远端像素不漂移；
- **边缘跟随**：`zoom > 1` 时，虚拟指针进入视口 16% 安全区（最小 24px、最大 35% 视口）后自动平移镜头，指针始终留在可视安全区；
- **指针灵敏度**：`base = clamp(1.45 / sqrt(zoom), 0.65, 1.55) × 0.5`，放大后移动更精细。

渲染端直接按目标尺寸重采样（BOT 模式 `drawImage` 指定 dst 尺寸，标准模式 TextureView 按 `offset/size` 布局），避免先栅格化再放大的模糊。

---

## 5. 输入队列与背压

`RemoteInputPump`（标准模式与 BOT 模式共用）：

- **移动合并**：队列尾部若为 `coalesce=true` 的 move，则用最新坐标覆盖，不产生中间态堆积；
- **严格保序**：`move → click` 按此顺序发送，离散事件不会越过前面的 move，点击不会落到旧坐标；
- **关键事件不丢**：队列超过 128 条时优先丢弃最老的合并 move，而不是丢弃 `up` / `key` / `type`；
- **单飞限速**：同一时刻只有一条在途，最小间隔 12ms；在途期间只入队，不并发写 WebSocket；
- **断连/关闭**：`close()` 清空队列并拒绝后续输入。

---

## 6. 代码落点

| 文件 | 职责 |
|---|---|
| `app/src/main/java/com/dsh/remote/ui/screens/chat/RemoteScreenProtocol.kt` | 共享输入事件、键鼠编码、keysym 映射、硬件按键路由、输入会话 |
| `app/src/main/java/com/dsh/remote/ui/screens/chat/RemoteScreenInteraction.kt` | 相机数学、挖孔避让、共享手势状态机、`Modifier.remoteScreenGestures` |
| `app/src/main/java/com/dsh/remote/ui/screens/chat/RemoteScreenKeyboard.kt` | `ImeAnchorEditText`、`RemoteKeyToolbar`、`RemoteKeyChip` |
| `app/src/main/java/com/dsh/remote/gateway/RemoteInputPump.kt` | 输入队列、移动合并、单飞发送 |
| `app/src/main/java/com/dsh/remote/gateway/HostScreenWsStream.kt` | 标准模式 `DSHV` 流：帧背压 + 关键帧恢复 + 共享输入泵 |
| `app/src/main/java/com/dsh/remote/gateway/ScreenWsStream.kt` | BOT 模式 `DSH1` 流：脏块解析 + 共享输入泵 |
| `app/src/main/java/com/dsh/remote/ui/screens/chat/HostScreenSidebar.kt` | 标准模式全屏：复用共享手势、键盘与输入会话 |
| `app/src/main/java/com/dsh/remote/ui/screens/chat/BotVirtualScreenSidebar.kt` | BOT 模式全屏：复用共享手势、键盘与输入会话 |

---

## 7. 后续可扩展项

- 原生扫描码 down/up 通道：服务端增加 `keydown/keyup + scancode + modifiers` 后，可支持长按重复、游戏键位与更精确的物理键盘布局；
- 剪贴板同步：对齐 RustDesk 的文本剪贴板消息，减少非 ASCII 文本走 `type` 的粘贴依赖；
- 传输统计与自适应：在 `CTRL_JSON` 增加 `ack_stats`，结合发送队列深度做标准模式码率/帧率自适应；
- 自动重连：连接失败后按指数退避重建 WebSocket，并复用 `stream_pause` 暖连接语义；
- macOS 标准模式补齐 Home/End/PageUp/PageDown/F1–F12 的 CGKeyCode 映射。

---

## 8. 1.2.3 问题修复记录

| 问题 | 根因 | 修复 |
|---|---|---|
| 放大后画面横向挤压、上下不缩小、点击错位 | 标准模式 `TextureView` 使用 `Modifier.size` 被父 `Box` 约束夹回视口宽度，实际绘制尺寸与 `metrics()` 不一致 | 改为 `wrapContentSize(unbounded = true) + requiredSize`，按真实 `drawWidth/drawHeight` 溢出渲染；点击/光标/手势统一使用同一份 `metrics()` |
| 触控模式仍显示鼠标指针 | 标准模式在 `TOUCH` 分支仍绘制服务端光标 | `TOUCH` 分支不再绘制任何鼠标指针，仅在按住期间显示触点反馈，松手立即清除 |
| 拖拽松手后远端仍处于拖拽 | 手势协程被系统取消/重组销毁时只取消长按任务，没有补发 `mouseup` | 整个手势包进 `try/finally`，异常取消时对 `DRAGGING/TOUCH_DRAGGING` 补发 `Up` 并清空触点/视觉状态 |
| macOS 拖拽窗口松手才移动 | macOS 主机端 `move` 始终发送 `.mouseMoved`，按住状态下应发送 `.leftMouseDragged` 等拖拽事件 | 主机端记录 `pressedMouseButton`，`move` 根据按下的键发送 `left/right/otherMouseDragged` |
| Linux 点击要等下一次手势才生效 | X11 主机端 `XFlush` 后事件可能未及时处理；同时 `MediaCodec` 非关键帧只做 0ms 输出尝试，静态桌面单帧输出留到下一帧才上屏 | Linux 主机端改为 `XSync` 并在点击前同步指针移动；`HostScreenDecoder` 每帧都排空输出并等待本帧输出（非关键帧 3×6ms） |

## 9. 标准模式无感接管、只读悬浮窗与 Android 原生画中画（1.2.8）

- **全屏自动接管**：标准模式全屏展开即自动接管，退出即交还；不再提供手动接管/交还按钮。
- **应用内悬浮窗（只读）**：侧边栏「浮窗」打开可拖动/可缩放小窗，与 App 页面同时存在。浮窗不发送触控/键鼠事件，不能控制远端屏幕；单指拖动窗口、双指捏合自由缩放窗口（保持远端宽高比）。
- **PiP 风格控制层**：点击浮窗显示「放大」与「X 关闭」按钮，再次点击隐藏；隐藏状态只显示远程画面，不显示任何按钮/标题。
- **侧边栏不重复显示**：浮窗打开期间侧边栏预览区只显示「屏幕正在悬浮窗显示」占位，不挂载第二路屏幕画面；关闭浮窗后自动恢复预览。
- **离开 App 自动原生 PiP**：应用内浮窗打开时按 Home / 切到其他应用，自动调用 `enterPictureInPictureMode`，由系统提供关闭/展开按钮；回到 App 恢复应用内只读浮窗。
- **Surface 栈**：ViewModel 用 Surface 栈管理预览、全屏、浮窗与 PiP 的 TextureView，切换时自动把解码 Surface 切到当前窗口。


## 10. 悬浮窗抖动修复（1.2.9）

- **根因**：应用内悬浮窗的拖动/缩放手势层位于窗口自身内部，之前用 Compose 的本地指针坐标计算位移与双指指距。窗口 `offset` / `size` 每帧变化后本地坐标随之改变，位移被重复叠加，形成正反馈，表现为拖动抖动与缩放跳动。
- **修复**：浮窗手势层改为 `pointerInteropFilter`，直接读取 `MotionEvent.rawX/rawY`（屏幕原始坐标）计算单指位移和双指指距；窗口自身的位置/尺寸变化不再影响手势输入。
- **补充**：双指抬起一根后重置单指基准；缩放/拖动边界使用当前窗口宽高实时重算，避免缩放后越界；`ACTION_CANCEL` 重置双指状态。
