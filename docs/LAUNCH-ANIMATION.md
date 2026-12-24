# QuayBot 启动动画（Bot 轮换版）

参考图：深炭黑全屏留白、中央 bot 脸、底部衬线字标。
QuayBot 把这套构图落在 **bot 形象模块** 上：中央不是静态贴图，而是内置 bot 画廊逐个轮换，
每个 bot 停留 1 秒，使用 **毛绒材质（plush）** 和各自的内置色板，动作、表情和轻微 3D 朝向每次启动随机；
不开启轨道粒子 / 角标 / 状态粒子。

![启动动画预览](../ui-preview/launch-splash.png)

深色模式（背景跟随 App 画布底 `#000000`）：

![深色模式启动动画预览](../ui-preview/launch-splash-dark.png)

## 画面

| 元素 | 规格 |
|---|---|
| 背景 | 浅色模式 `#191919` 深炭黑；深色模式跟随 App 画布底 `#000000`（`@color/launch_bg` 日夜资源），全屏，无渐变 / 无卡片 / 无描边 |
| 中央形象 | 104dp 容器，居中上移 48dp（约屏高 43.5%），`plush` 毛绒材质；每个 bot 使用 Image-bot `paletteFor(id)` 的内置主色与眼睛色 |
| 字标 | 底部居中，`FontFamily.Serif` 31sp Medium，暖白 `#F4F1EA`，前置 5dp 品牌橙圆点 |
| 构图 | 大面积留白；形象与字标之间不放任何说明文字 |

## 时间线

内置 bot 数量以 `BotAvatarCatalog.items` 为准（当前 7 个：Sphere / Phantom / Guardian / Neko / Orbiter / Star / Spark）。
动画最长 = `bot 数量 × 1.0s + 0.38s` = **7.38s**；减弱动态效果时自然退场缩短为 0.20s，仍保持每只 1.0s。
**实际启动页时长跟随 App 启动时间**：App 就绪时 0.16s 自动淡出，未播完的槽位直接跳过；
同时保证最短展示 1.0s（热启动 / 已连接时也能看到首个 bot，不会一闪而过）——启动 1 秒就约 1 秒结束，2 秒就约 2 秒结束。

| 时间 | 动作 |
|---|---|
| 0 → 420ms | 第一个 bot 从下方 12dp、0.88 倍、透明中浮起；强减速曲线 `cubic-bezier(0.23, 1, 0.32, 1)` |
| 300 → 820ms | 字标淡入并上移 10dp |
| 0 → 7.0s | 7 个内置 bot 轮换，每只 1.0s；槽位前 220ms 淡入 + 0.92→1 缩放，最后 160ms 淡出 + 1.06 放大；同一毛绒 GL 视图原地换 mesh / 颜色 |
| App 就绪 | 播满最短 1.0s 后立即 0.16s 自动淡出，不等剩余槽位；没有手动跳过入口 |
| 7.0 → 7.38s | 自然退场：整屏淡出；形象上浮 8dp 并放大到 1.04 倍；字标上移 6dp；露出已经加载好的 App |

App 从第一帧起就在启动层下面正常组合和加载，启动动画只做覆盖层，不阻塞连接 / 会话恢复。
**每次从桌面图标启动都播放**：冷启动、热启动（`onNewIntent`）、进程恢复都会重新触发启动动画；
通知点击、深链回调、最近任务返回不播放，直接进入目标页。

## 每个 bot 的随机动作

`buildLaunchBotPlans()` 在每次启动时生成一份 7 个槽位的脚本：

- **顺序**：品牌默认 `shape-sphere` 先出场（与系统启动图标同形），其余按内置画廊顺序，保证每个内置 bot 都出现一次、不连续重复；
- **动作状态**：从 `idle / working / waiting / alert` 打乱分配，驱动弹跳 / 执行节拍 / 叹气 / 警觉脉冲；避开 `thinking`（三圆点）、`done`（完成粒子）和 `blocked`（感叹号）；
- **表情**：从该状态在模块里的合法表情池随机抽一个，锁定为该槽位的主表情（`HAPPY / JOY / CURIOUS / LOVE / SURPRISED / FOCUSED / ...`）；
- **3D 朝向**：yaw ∈ [-0.15, 0.15]rad，pitch ∈ [-0.10, 0.10]rad，给毛绒形象一点随机侧转；
- 眼环形变、独立眨眼、弹簧过渡、身体噪声相位全部由 `BotAvatarView` 的 48 点眼环 + `GrokScheduler` 实时驱动。

材质固定为 `plush`，轨道粒子、通知角标和状态粒子全部关闭。启动页复用同一个 `BotAvatarView`，
换 bot 时只更新 mesh / 颜色 / 动作，避免每 1 秒新建一次 GLES 上下文。进入会话后仍使用用户自己的 bot 形象和材质偏好，启动页不写回偏好。

## 内置颜色

颜色按 Image-bot `src/app/main.ts` 的 `paletteFor(def)` 规则计算：对 avatar id 做 32 位 FNV-1a，
取 12 套内置色板之一（`PALETTES`）。当前 7 个内置 bot：

| bot | 色板 | 主色 | 眼睛 |
|---|---|---|---|
| Sphere | coral | `#ff6a1a` | `#141622` |
| Phantom | indigo | `#4f46e5` | `#fafaff` |
| Guardian | teal | `#0d9488` | `#fafaff` |
| Neko | obsidian | `#27272a` | `#fafaff` |
| Orbiter | indigo | `#4f46e5` | `#fafaff` |
| Star | cobalt | `#2563eb` | `#fafaff` |
| Spark | teal | `#0d9488` | `#fafaff` |

与 Image-bot 的确定性映射一致，所以 Indigo / Teal 各出现两次。

## 系统衔接

- Android 12+ 的系统启动画面在 `values-v31/themes.xml` 里使用同一 `@color/launch_bg` 底和 `ic_launch_bot` 橙色 bot 图标；
  系统图标退场后，Compose 的 `LaunchSplash` 在同一位置把 bot 浮起；
- 启动窗口底色使用 `@color/launch_bg`：`values/colors.xml` 为 `#191919`，`values-night/colors.xml` 为 `#000000`，
  Android 12+ 的 `windowSplashScreenBackground` 也引用同一资源，深色模式启动层与主界面纯黑底无缝衔接；
- 启动画面期间系统栏固定亮色图标，退场后由 `MainActivity` 按 App 当前深浅主题恢复；
- 系统关闭动画（`ValueAnimator.areAnimatorsEnabled() == false`）时：无缩放 / 无位移 / 无弹跳，只保留透明度变化和每只 1 秒轮换。

## App 启动就绪判定

`GatewayApp` 在以下任一条件成立时回调 `onStartupReady`：

- 已连接（`activeLive != null` / `activeCodexEntry != null` / `activeAntigravityEntry != null`）；
- 没有任何主机条目（登录弹窗已可交互）；
- 连接失败且重试入口已可交互（`connectionBannerError`）。

`LaunchSplash` 收到 `appReady = true` 后，等最短 1.0s 展示时间满足，再开始 0.16s 自动退场；
如果已经进入 7.0s 后的自然退场段，则让自然退场走完。没有手动点击跳过，也不再显示「轻触跳过」。

热启动重播时，`MainActivity` 通过 `splashRequest` 重新显示启动层，并递增 `startupSignal` 让 `GatewayApp`
重新上报一次就绪状态；已连接的热启动会立即就绪，因此播放最短 1.0s 后自动退场。

## 代码位置

| 文件 | 作用 |
|---|---|
| `app/src/main/java/com/dsh/remote/ui/screens/chat/LaunchSplash.kt` | 启动层 Composable、纯函数时间线、随机槽位脚本 |
| `app/src/main/java/com/dsh/remote/ui/MainActivity.kt` | 冷启动判定、覆盖层 z 序、系统栏明暗切换 |
| `app/src/main/res/values-v31/themes.xml` | Android 12+ 系统启动画面底色与图标 |
| `app/src/main/res/drawable/ic_launch_bot.xml` | 与 shape-sphere 同源的橙色 bot 启动标记 |
| `app/src/test/java/com/dsh/remote/ui/screens/chat/LaunchSplashTimelineTest.kt` | 时间线、总时长、随机槽位覆盖与合法性单测 |
| `ui-preview/launch-splash.html` | 浏览器可交互预览（重播 / 暂停 / 0.25× / 拖动时间线） |

## 验证

- `./gradlew :app:testDebugUnitTest --tests "com.dsh.remote.ui.screens.chat.LaunchSplashTimelineTest" --offline`：
  **18 例全绿**；
- `./gradlew :app:testDebugUnitTest --offline`：全量 debug 单测通过；
- `./gradlew :app:assembleRelease --offline`：通过，产物 `dist/QuayBot-1.1.7.apk`（v2 签名校验通过）；
- 变更资源 `themes.xml` / `values-v31/themes.xml` / `ic_launch_bot.xml` 经 `aapt2 compile` 通过；
- 浏览器预览：`ui-preview/launch-splash.html`（重播、暂停、0.25×、拖动时间线），并已渲染
  `launch-splash.png` / `launch-splash-bots.png`；
- 本轮环境没有已连接模拟器 / 真机，Compose 实机手感与系统启动画面衔接待装包复看。
