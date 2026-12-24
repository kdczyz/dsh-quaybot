# Bot 形象模块（Image-bot / Grok 引擎）

对话页顶部居中悬浮一个 bot 形象（无边框、无文字，只有形象本身，大小约为原卡片的 2/3），
形象定义与表情/动作取自桌面端 **Desktop/Image-bot（Avatar Forge，Grok 引擎主线）** 项目
（MIT，同一条 `body.path + eyes` 契约），已按上游 `c17c85f` + `152dd3c` 两次提交重新对接；
在 Compose 里**原生绘制**（不走 WebView），移植了它的 **48 点闭合眼环 + 三缓冲弹簧 +
15 表情库 + 12 黏土色板 + 双节奏状态机 + 轨道粒子/通知角标**。
它的**动作状态由 agent 回复轨迹驱动**，空闲时由状态表情池自动轮换表情（详见下文）。

![悬浮形象](assets-bot-avatar-module.png)

> 完全透明悬浮：形象是纯 `Canvas` 绘制，没有卡片、边框、底色或投影（早期版本有一层
> `Modifier.shadow` 的圆影，看起来像"背板"，已移除）。它浮在页面之上，背后就是页面本身。

## 动画与表情

渲染循环每帧 `withFrameNanos` 推进 `GrokScheduler` + `SpringEyeEngine`，只触发重绘、不触发重组：

- **待机**：呼吸式漂浮 + 表情池自动轮换（neutral/happy/curious/shy/sleepy）+ 独立眨眼 + 随机 poke；
- **思考 / 执行 / 等待 / 阻塞 / 完成 / 警觉**：各自的表情池 + 身体节拍（弹跳、歪头、粒子绽放等）；
- **眼睛**：48 点闭合眼环逐点形变（含爱心眼 heartRing），三缓冲弹簧过渡（k=220, c=18），
  独立眨眼（含连眨 1→0.08→1），视线低通滤波；不再是旧的六参数 pill/arc/slit 拼合。

## Grok 引擎主线（2026-11-26 重新对接）

上游两次提交（`c17c85f` 同步 Grok 引擎、`152dd3c` 清理 + 接口文档）后，主线已完全切换为
`src/bot/` 的 Grok 引擎。Android 端相应重写（`BotAvatarRender.kt` / `BotAvatarView.kt`）：

| 上游模块 | Kotlin 对应 | 实现 |
|---|---|---|
| `ring.ts` | `createEyeRing` / `expressionRings` / `lerpPair` / `ringPath` | 48 点闭合眼环，超椭圆 + squint/bend/lid/floor/shear/tilt，15 表情库（含爱心眼 heartRing），逐点插值成平滑 Path |
| `spring.ts` | `SpringEyeEngine` | 三缓冲（source/target/display）+ 二阶阻尼弹簧（k=220 c=18，子步积分）+ 独立眨眼（含连眨）+ 视线低通 |
| `scheduler.ts` | `GrokScheduler` / `cadenceOf` | 双节奏状态机：表情池按状态间隔轮询、独立眨眼定时器、7–14s 随机 poke |
| `palettes.ts` | `BotPalette` / `PALETTES` | 12 套黏土色板（coral/cobalt/emerald/…），按主色匹配 |
| `effects.ts` | `drawOrbit` / `drawBadge` | 6 颗轨道粒子（工作/思考/警觉速度不同）+ 右上通知角标 |
| `pose.ts` | `computeBodyPose` / `noise` | 无状态噪声 + 身体节拍（呼吸/弹跳/歪头/粒子绽放）扁平近似 |

眼环 15 表情（用上游 ring.ts 渲染核对）：

![Grok 眼环表情](assets-bot-avatar-grok.png)

## 自动轮询表情 / 动作（Image-bot）

调度器（`BotScheduler`）把「业务状态」与「动画节奏」解耦，**不需要任何交互就会自己换表情**：

| 状态 | 表情池 | 轮换间隔 | 眨眼间隔 |
|---|---|---|---|
| idle | neutral / happy / curious / shy / sleepy | 3.2–6.8s | 2.2–3.8s |
| thinking | curious / skeptical / focused / confused | 3.5–7.0s | 2.4–4.2s |
| working | focused / smug / joy / neutral | 2.8–5.5s | 1.9–3.2s |
| waiting | bored / sleepy / shy / curious | 3.8–7.2s | 2.8–4.8s |
| blocked | sad / confused / angry | 2.4–4.8s | 2.2–3.6s |
| done | joy / love / happy | 2.0–4.2s | 2.0–3.4s |

- 表情切换走 **420ms 指数缓动**（先快后慢），中途再切从当前形变继续；
- 另有独立眨眼定时器（偶发连眨）与 7–14s 一次的随机「逗一下」瞬时表情（1.6s 后弹回）；
- 15 种表情（neutral/happy/joy/love/surprised/curious/skeptical/sleepy/bored/sad/angry/focused/confused/shy/smug）
  全部是 **48 点闭合眼环逐点形变**（含爱心眼 heartRing），由弹簧插值过渡，不是换图；
- 身体另有状态节拍：呼吸、开心弹跳、爱心心跳、思考歪头、工作视线跳动、等待叹气、阻塞感叹号、完成粒子绽放。

![Image-bot 表情](assets-bot-avatar-moods.png)

## 设置页（Bot 形象自定义）

- 顶部预览区**可拖动手动 3D 转动**（yaw ±0.9rad / pitch ±0.6rad），角度会保存到本地；
- **材质三态**（对齐 Image-bot `material`）：**平面 flat**（纯色填充）、**黏土 clay**（3D 体积网格 +
  柔和体积明暗/高光，GLES3 渲染，可拖动真 3D 转动）、**毛绒 plush**（移植 Image-bot 原生
  `dom/fluffy` WebGL 渲染：实体底层 + 5 层毛壳 + 单根弯曲毛丝 + 3D 毛流噪声/染料渐变，GLES3 渲染）。
  旧版 `clay` 布尔开关与 `material=fluffy` 已合并迁移为单一 `material` 字段（`clay` / `flat` / `plush`），
  内置形象与 Image-bot 当前 SHAPES（sphere/star）+ gallery（ghost/guardian/neko/orbiter/spark）一一对应；
  与旧网关通信时自动用兼容编码（黏土 → `flat + clay=true`，毛绒 → `fluffy + clay=true`，平面 → `flat + clay=false`），
  避免材质保存后被网关重置为平面；
- **主体配色**：预设色板 + 「自定义颜色」按钮展开 **HSV 调色盘**（SV 面板 + 色相条，点击/拖动选色），
  替代原来手填 HEX 输入框；
- 移除了设置页里所有外部开源声明文字，只保留形象本身与操作项；
- 修复默认黑色：偏好加载时对非法/过暗 HEX 与已删除的形象 id 做迁移回落，
  默认形象为 mochi、默认色 `#ff8a1f`。

![橡皮泥质感](assets-bot-avatar-clay.png)

## 穿模修复（2026-11-26）

上游 `body.path` 是**复合路径**（头 + 耳朵/附件，多个子路径绕向相反）。若把整条路径当作一个
`android.graphics.Path` 用 nonzero 填充，子路径之间绕数抵消会产生白孔 —— Neko 右耳曾出现一个
白色椭圆（穿模）。

修复：`BotAvatarView.parseAvatar()` 按 `M/m` 把复合 path **拆成多个子路径分别填充**，与上游
Image-bot 的 `splitSubpaths()` 行为一致。已用浏览器逐 avatar 对比验证（10 个 gallery + 9 个标准躯干全部正常），
并加了 `BotAvatarClippingTest` 回归测试（Neko 必为 3 个子路径、全部闭合）。

![穿模修复前后](assets-bot-avatar-clipfix.png)

## 轨迹胶囊与顶部渐变

形象**下方**一枚实时轨迹胶囊（透明背板、随内容出现/消失，空闲时自动隐藏只剩形象）。
胶囊**锚定顶部中间**：宽度/高度变化时以顶中为锚点对称过渡（`animateContentSize` +
`Alignment.TopCenter`，480ms 减速曲线，先快后慢），全程不抖动：

- 收起态最多展示 14 个字符（超出省略号，能放下「XXbot 正在思考…」）；**点击气泡**后原地放大
  （最大 320dp、最多 4 行）显示全部内容，4 秒后自动收起；连接异常时点击仍为重试；

- 任务进行时实时显示当前轨迹：`调用工具 · <当前命令/工具>`、`思考中…`、`排队中…`、`等待确认…`、`已完成`；
- **BOT / 群聊模式统一带上 BOT 名字**：`小白bot 正在思考…`、`小白bot 排队中…`、`小白bot 等待确认…`；
  群聊里这条文案就是「当前发言 BOT 正在干嘛」，由房间状态驱动（发言中=思考、多 BOT 发言=执行、
  `needsYou`=等待确认、暂停/停滞=讨论已暂停），不再在消息列表底部单独占一行；
- 连接相关通知也在这个胶囊里展示：`正在连接网关…`（带 spinner）、`连接失败 · 点击重试`（点击即重试）、
  `请先添加主机` 等；
- 连接异常时胶囊边框变红、可点击重试；顶栏不再重复显示连接横幅，避免和形象重叠。
- 出现/消失为淡入淡出（无缩放），配合顶中锚定的尺寸动画，不产生位移抖动。

页面顶部新增**渐变虚化层**：消息滚动到顶栏 / 形象后面时，从页面底色到透明柔和过渡
（`Brush.verticalGradient`，156dp），形成毛玻璃式消隐。

## 群聊里的 BOT 头像与名字

群聊（`BotRoomTranscriptView`）里每条 BOT 回复都带头像和名字，和微信群消息一致：

- 头像：30dp 圆形底盘（BOT 主题色 16% 铺底）+ 26dp 静态形象，和左侧栏 / 顶栏 / 虚拟屏同一套形象；
- 名字：BOT 名 + 角色徽标（有角色时），正文按 `38dp` 缩进与名字左缘对齐；
- 解析顺序由 `resolveRoomMessageAuthor` 统一确定：房间成员快照（含 12 字段 `avatar`）→
  全局 BOT 名单（成员缺头像 / 改过名时兜底）→ 消息自带 `botName`/`color` →
  按 `botId` 确定性生成独立形象。**绝不退化成纯字母圆点**；

## 输入框按钮重构（参考样式）

- `+`：浅灰实心圆、无描边、深色加号；
- 模型胶囊：小圆角灰底，前置「M」小徽标 + 模型名，点击打开模型选择；
- 麦克风：纯图标（展开输入时无圆形底色）；
- 发送：圆形按钮，可发送时为主色蓝 + 白色 ↑，空输入时为柔和蓝灰 + 灰箭头；
- 运行中的「插话 / 排队」双通道按钮、停止按钮保留原有交互。

![输入框](assets-inputbar-refresh.png)

## 内置形象

![画廊](assets-bot-avatar-gallery.png)

## 结构

| 位置 | 作用 |
|---|---|
| `assets/image-bot-gallery/*.json` | 19 个定义：10 gallery + 9 标准躯干（上游 shapes.ts 导出） |
| `ui/screens/chat/BotAvatarCatalog.kt` | 19 个内置定义 = 上游 gallery 10 + `shapes.ts` 9 种标准躯干（circle/sphere/squircle/hexagon/cloud/capsule/droplet/star/blob，由 tsx 导出精确 path）（自动生成，勿手改） |
| `ui/screens/chat/BotAvatarModel.kt` | 轨迹信号 → 状态映射、配色/材质/体积偏好、SharedPreferences 持久化 |
| `ui/screens/chat/BotAvatarRender.kt` | Grok 引擎 Kotlin 移植：`ring.ts` 48 点眼环 + `spring.ts` 弹簧 + `scheduler.ts` 状态机 + `palettes.ts` 12 色板 + `pose.ts` 身体节拍 |
| `ui/screens/chat/BotAvatarView.kt` | **原生 Compose 渲染器 + 调度器**：眼环 Path 绘制、弹簧形变、橡皮泥(clay)、轨道粒子/角标、3D 转动；画廊原生网格 |
| `ui/screens/chat/BotAvatarModule.kt` | 顶部居中悬浮形象 + 自定义面板 |
| `ui/screens/chat/BotAvatarGeometryTest.kt` | 48 点眼环/弹簧/镜像/眨眼/色板/状态机/穿模回归单测 |

> **彻底不依赖 WebView / JS / canvas**：形象是纯 Compose Canvas 绘制。早期 WebView 方案
> 因部分机型 System WebView 无法执行脚本导致空白，相关 `assets/web/` 资产与工具脚本已删除，
> APK 不再打包这些死资源。

## 轨迹 → 动作映射

`BotAvatarSignals` 由 `LiveSession` 的实时投影推导（`GatewayApp` 里组装），
`deriveAvatarState()` 映射到 Image-bot/Grok 的七个状态：

| agent 轨迹 | 信号 | 形象状态 |
|---|---|---|
| 无活动 | 全部 false | `idle` 待命（开心） |
| 回复流式进行、无工具 | `running` | `thinking` 思考中 |
| 有命令 / 待办执行（`runningCommands` / `todos.inProgress`） | `running & working` | `working` 执行中 |
| 等待审批 / 未结算提问卡（`approvals` / `cards`） | `blocked` | `blocked` 等待确认 |
| 排队 / 建连中（`queuedItems` / 连接中） | `waiting` | `waiting` 等待中 |
| 一轮结束（running 由真变假） | 瞬时 | `done` 已完成（开心，2.6s 后回 idle） |
| 连接/运行异常 | `error` | `blocked` |

`working`/`thinking` 时，顶部会以轨迹细节（当前命令或待办）驱动其状态与配色。

## 自定义形象

点击悬浮形象打开自定义面板：

- **内置形象**：19 个（10 gallery + 9 标准躯干），原生网格缩略图点选即切换；
- **主体 / 眼睛配色**：预设色板 + 十六进制自定义；
- **橡皮泥质感**（clay，左上高光 + 右下内阴影）、**体积**（depth 0–14）、**跟随视线**、**轨道粒子**、**通知角标**、**手动 3D 转动**；
- **导入自定义 JSON**：粘贴 `version:1` 定义（`body.path` + `eyes`），应用后优先于内置形象。

偏好存 `SharedPreferences("dsh_bot_avatar")`，明文（非敏感）。

## 渲染与安全

形象是纯 Compose `Canvas` 原生绘制：`androidx.core.graphics.PathParser` 把 `body.path` 解析成
`android.graphics.Path` 后填充，眼睛按上游 48 点眼环形变用 `Canvas` 画；不涉及
WebView、JS、网络或本地文件访问，天然离线、无额外攻击面。偏好只存本地 `SharedPreferences`。

## 重新生成（上游更新后）

只需重新生成内置定义（原生渲染不再需要打包 JS 渲染器）：

```sh
# 1) 从上游 Image-bot 导出 9 个标准躯干定义（需 npx tsx）
npx tsx tools/export-shapes.ts        # 见 scripts 说明，输出 assets/image-bot-gallery/shape-*.json
# 2) 复制上游 gallery/*.json 到 assets/image-bot-gallery/
# 3) 重新生成 BotAvatarCatalog.kt
node tools/gen-image-bot-catalog.mjs
```

上游新增/修改画廊后，`BotAvatarCatalog.kt` 会自动带上新定义。

## 排障：形象/画廊一片空白（已解决）

早期 WebView 方案中，部分机型的 System WebView 无法执行打包后的 canvas 渲染器脚本，
`window.BotAvatarHost` 从未定义导致空白。现已彻底改为**原生 Compose 绘制**
（见 `BotAvatarView.kt`），不加载任何 WebView 内容，形象必定显示，且相关死资产已从 APK 移除。

## 启动动画（内置 bot 轮换）

冷启动画面用同一套 bot 形象模块轮换全部内置 bot：每只停留 1 秒，毛绒材质 + 各自内置色板，
动作状态、表情和轻微 3D 朝向每次启动随机；不开启粒子。深炭黑留白 + 底部衬线「QuayBot」字标，
启动页时长跟随 App 启动时间，App 就绪立即自动退场，没有手动跳过。每次从桌面图标启动（冷/热启动）都播；
深色模式背景跟随 App 画布底 `#000000`。
详见 [LAUNCH-ANIMATION.md](LAUNCH-ANIMATION.md)，可交互预览见 `ui-preview/launch-splash.html`。
