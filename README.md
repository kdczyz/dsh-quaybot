<div align="center">

<img src="./docs/images/logo.png" alt="QuayBot Logo" width="160" />

<h1>QuayBot &amp; acdRemote</h1>

<p><strong>随时随地掌控你的 DeepSeek Harness（DSH）与多 BOT 团队，桌面端一键聚合四端 Agent 节点。</strong><br/>
面向 AI Agent 编排与人机协同的开源全端方案：Android 客户端 <strong>QuayBot</strong> 与 macOS / Windows / Linux 桌面宿主机客户端 <strong>acdRemote</strong>——集 <strong>E2EE v2/v3 零信任加密中继</strong>、<strong>DSH / Antigravity / Codex / Hermes 四端聚合</strong>、<strong>手机端内置 BOT 虚拟浏览器（MCP）</strong>、<strong>PC 端可交互 BOT 虚拟屏与主屏幕共享</strong>、<strong>多 BOT 群聊调度</strong>、<strong>零暴露 SSH 隧道</strong>与<strong>本机自托管 DSH</strong> 于一身。</p>

<p>
  <a href="https://github.com/kdczyz/dsh-quaybot/releases"><img src="https://img.shields.io/badge/QuayBot-1.1.8-2563EB?style=flat-square" alt="QuayBot Version" /></a>
  <a href="https://github.com/kdczyz/dsh-quaybot/releases"><img src="https://img.shields.io/badge/acdRemote-1.2.0-0D9488?style=flat-square" alt="acdRemote Version" /></a>
  <img src="https://img.shields.io/badge/platform-Android%20%7C%20macOS%20%7C%20Windows%20%7C%20Linux-3DDC84?style=flat-square" alt="Platform" />
  <img src="https://img.shields.io/badge/Kotlin-2.0.20-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/E2EE-v2%2Fv3%20AES--256--GCM-0EA5E9?style=flat-square" alt="E2EE v2/v3" />
  <a href="./LICENSE"><img src="https://img.shields.io/badge/license-MIT-10B981?style=flat-square" alt="License" /></a>
</p>

<p>
  <strong>简体中文</strong> ·
  <a href="./README.en.md">English</a> ·
  <a href="./README.ja.md">日本語</a>
</p>

<p>
  <a href="#核心亮点">核心亮点</a> •
  <a href="#acdremote-桌面端控制台">acdRemote 桌面端</a> •
  <a href="#手机端-bot-虚拟浏览器">手机端虚拟浏览器</a> •
  <a href="#pc-端-bot-虚拟屏">PC 端虚拟屏</a> •
  <a href="#多-bot-通信与群聊协作">BOT 群聊协作</a> •
  <a href="#remote-模块端到端加密策略">Remote 加密策略</a> •
  <a href="#连接方式对比">连接方式</a> •
  <a href="#系统架构">系统架构</a> •
  <a href="#快速开始">快速开始</a>
</p>

</div>

---

> [!NOTE]
> 本项目仅用于连接你自有或已获明确授权的 DeepSeek Harness（DSH）主机，或在手机本地运行自托管 DSH 实例。

## 核心亮点

离开电脑工位后，用手机浏览器远程管理 AI Agent 往往面临三大痛点：切后台 WebSocket 断联、无法安全高效查看或接管 Agent 的图形界面操作、公网转发存在隐私泄露与端口暴露风险。

**QuayBot** 以原生 Android 架构重构整套控制面，围绕四大核心能力打造端云一体的 Agent 随身工作站：

| 核心模块 | 解决什么问题 | 关键技术实现 |
|---|---|---|
| **手机端 BOT 虚拟浏览器** | 手机本地无 PC 也能让 BOT 自主上网、检索、填表与人机接力 | 离屏 `VirtualDisplay + Chromium WebView` + 8 项 `mcp__browser__*` 语义工具 + 同实例零延迟前台接管 + L1/L2 分级冻结 |
| **PC 端 BOT 虚拟屏** | 手机远程实时看清并接管 PC 上 BOT 的桌面操作，低带宽不卡顿 | `DSH1` 二进制增量瓦片流（WebSocket 双向复用）+ 跨平台 MicroVM（Linux / WSL2 / macOS VZ）+ 物理全屏触控与 `NEED_HUMAN` 接管 |
| **多 BOT 通信与群聊协作** | 单 Agent 上下文过载，复杂任务需要多角色分工、讨论与接力 | `/botmode/api/*` 团队编排 + 自动/主控群聊调度 + 独立模型/审批/会话槽位 + 审批/提问/接管高优推送 + 定时例程与产物收发 |
| **Remote 端到端加密策略** | 跨公网中转不能信任中继服务器，且要兼顾扫码、口令与账号免密 | **E2EE v2**（ECDH P-256 + HKDF-SHA256 + AES-256-GCM + `tunnelId` 强域分离）+ 零知识 PBKDF2 口令认证 + 中转盲转发 + PSK 在线轮换 |
| **acdRemote 桌面端** | 一台电脑同时托管多个 Agent，需要跨平台后台托盘与零配置安全中继 | 独立仓库 [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote)；聚合 **DSH / Antigravity / Codex / Hermes** 四端、内置 BotScreen 与主屏幕共享、系统钥匙串保险库、LAN 直连不限速与五项自检，每次 QuayBot 发版自动联编同步发布 |

### 实机展示

<div align="center">

| 内置浏览器与主机信息 | BOT 对话主页 | BOT 列表抽屉 |
|:---:|:---:|:---:|
| <img src="./docs/images/screenshots/browser-host.jpg" alt="内置浏览器与主机信息" width="240" /> | <img src="./docs/images/screenshots/chat-home.jpg" alt="BOT 对话主页" width="240" /> | <img src="./docs/images/screenshots/bot-drawer.jpg" alt="BOT 列表抽屉" width="240" /> |
| **性能用量面板** | **工作区主页** | **会话列表** |
| <img src="./docs/images/screenshots/performance.jpg" alt="性能用量面板" width="240" /> | <img src="./docs/images/screenshots/workspace-home.jpg" alt="工作区主页" width="240" /> | <img src="./docs/images/screenshots/session-list.jpg" alt="会话列表" width="240" /> |

</div>

---

## acdRemote 桌面端控制台

[`acdRemote`](https://github.com/kdczyz/acdRemote) 作为独立仓库维护，为 **macOS（arm64 / x64）**、**Windows（x64）** 与 **Linux（x64）** 提供统一的桌面登录与 E2EE 聚合中继宿主机客户端；每次本仓库推送新的 `v*` 发布标签时，CI 会自动拉取 `kdczyz/acdRemote` 源码联编三端安装包，并与 QuayBot Android APK 一并发布在同一个 Release 中。登录一个账号即可将本机的 **DSH Web**、**Antigravity Desktop Hub**、**Codex** 与 **Hermes Gateway** 四端能力、内置 **BotScreen 虚拟屏** 与 **主屏幕共享** 安全挂载到同一加密节点。

> 以下界面截图已对真实邮箱、设备 ID、公网入口后缀、指纹、局域网 IP 及主机名做脱敏遮挡处理。

### 1. 运行总览

<div align="center">
  <img src="./docs/images/screenshots/acdremote-overview.png" alt="acdRemote 运行总览界面" width="820" />
</div>

- **单节点状态与快速复制**：顶部集中展示本地 E2EE 代理端口、中继在线状态、设备指纹与「E2EE 严格零知识」标识，支持一键复制 **设备 ID**、**公网入口** 与 **局域网直连** 地址。
- **四端服务自动探测与挂载**：实时显示 **DSH Web**（对话与虚拟屏）、**Antigravity**（Desktop Hub / ConnectRPC）、**Codex**（app-server 共享守护进程）与 **Hermes**（Gateway / 账号密码认证）的挂载状态、版本与端口，绝不强杀或重启运行中的现有进程。
- **屏幕能力与中继泳道**：同页管理 **BotScreen 虚拟屏** 与 **主屏幕共享**（macOS ScreenCaptureKit / Windows DXGI / Linux X11，支持 LAN 码率/帧率无限制与一键启停），底部汇总中继泳道、故障转移与重连次数。

### 2. 账号与中继 / 网络与安全策略

<div align="center">
  <img src="./docs/images/screenshots/acdremote-account-relay.png" alt="acdRemote 账号与中继及网络与安全策略界面" width="820" />
</div>

- **客户端与系统钥匙串保护**：清晰呈现客户端版本（`1.2.0`）、安全存储状态（macOS 钥匙串 `safeStorage` 密文保险库）、旧版数据迁移结果与系统登录项状态；支持一键勾选开机静默自启、打开数据目录与跳转系统登录项设置。
- **LAN 不限速与中继独立限流**：可自定义本地 E2EE 代理端口、局域网直连端口、DSH / Hermes 固定端口与数据目录，并独立配置中继桌面码率上限（kbps）、帧率上限（fps）、文件限速（MB/s）与单文件大小上限（MB，填 `0` 为不限）；**局域网直连始终不受码率、帧率与文件大小限制**。

### 3. 日志与全链路诊断

<div align="center">
  <img src="./docs/images/screenshots/acdremote-logs-diagnostics.png" alt="acdRemote 日志与全链路诊断界面" width="820" />
</div>

- **五项全链路自检**：点击右上角 **「运行五项自检」**，一次性检查 DSH、Antigravity、Codex、Hermes 与中继连通性。
- **实时日志排障终端**：支持按日志级别筛选、一键复制与清空；左下角状态栏常驻显示当前节点状态与登录账号，方便配合移动端快速定位连接与权限问题（如 macOS 屏幕录制授权提醒）。

---

## 手机端 BOT 虚拟浏览器

当使用**手机本机自托管 DSH**（无需外接电脑）时，QuayBot 在 App 内置了一套零额外进程、与桌面版 `ScreenBridge` v4 契约 100% 对齐的轻量虚拟浏览器引擎（`AndroidBotScreenServer`，仅监听 `127.0.0.1:<随机端口>` + 随机 `X-Admin-Token`）：

- **结构化语义浏览器 MCP（`mcp__browser__*`）**：
  - 通过内置 `/mcp`（Streamable HTTP / JSON-RPC 2.0）自动注册至本机 DSH，向每个 BOT 原生提供 **8 项语义工具**：
    - `browser_navigate`（导航/搜索并等待页面就绪）
    - `browser_snapshot`（提取交互元素树、分配稳定 `e1, e2...` 引用与坐标及正文摘要，相比纯截图可**节省约 95% 视觉 Token**）
    - `browser_click`（按 `ref` / CSS 选择器 / 文本精确点击，同步触发前台点击脉冲动效）
    - `browser_fill`（兼容 React / Vue 受控组件的精准清空与输入，杜绝粘贴重复）
    - `browser_extract`（提取正文、链接或执行轻量只读 JS）
    - `browser_scroll` / `browser_tabs`（多标签管理、前进后退刷新、PC/移动版 UA 切换） / `browser_wait`
- **同实例无缝前台接管与旁观（`BotInAppBrowserDialog`）**：
  - 点击即可将后台运行中的**同一个 Chromium WebView** 零延迟挂载到应用内原生 Compose 浏览器界面，完整保留登录态、Cookie 与当前 DOM 状态。
  - 旁观模式实时绘制 Agent 最近一次操作的脉冲定位提示（`BotBrowserAgentPulse`）；退出接管时瞬间归还后台离屏容器，BOT 无缝续跑。
- **Fail-Closed 人机租约锁**：
  - 与桌面端对齐的 `BotScreenLeaseLock`（`epoch` 代际 + 落盘 fail-closed），人类接管（`HUMAN_TAKEOVER`）期间所有 Agent 浏览器/屏幕写操作均严格返回 HTTP `423`，彻底避免人机抢焦点。
- **L1 / L2 分级自动冻结（省电控内存）**：
  - 闲置 **45 秒** 进入 **L1 轻冻**（释放 `VirtualDisplay` 与 `ImageReader` 显存并暂停 WebView，毫秒级唤醒）；
  - 闲置 **180 秒** 进入 **L2 深冻**（序列化多标签 URL 与滚动快照后彻底销毁 WebView 与 Presentation，驻留内存 `< 1 MB`、CPU 占用 `0%`），下次任务调用自动恢复现场。

---

## PC 端 BOT 虚拟屏

连接远端 PC / 服务器宿主机的 `dsh-quay-bot` 与 `BotScreen` 网关时，QuayBot 为每个 BOT 提供独立的桌面级实时监控与全屏远程操控体验：

- **跨平台虚拟桌面与一键部署**：
  - 兼容 Linux 原生容器、**Windows WSL2 MicroVM**（`win-wsl2-microvm`）与 **macOS Virtualization MicroVM**（`macos-vz-microvm`），手机端可直接探测镜像源延迟、触发一键拉起虚拟屏环境，并管理完整生命周期（`STOPPED` / `STARTING` / `FROZEN` / `AGENT_ACTIVE` / `NEED_HUMAN` / `HUMAN_TAKEOVER`）。
- **`DSH1` 增量瓦片协议与双向 WebSocket 流**：
  - 画面下行与键鼠输入上行复用同一条 WebSocket 连接（在 Remote 加密模式下自动隧道封装进 `E2eWebSocket`）；
  - 采用自研 **`DSH1`** 二进制帧协议（`"DSH1" | headerLen | JSON header | WebP tiles`），支持相邻脏瓦片按行合并（run-length span）与跨帧像素缓冲区复用；**画面静止时零编码、零流量**，弱网环境自动平滑降级为高速轮询预览。
- **物理全屏沉浸操控与挖孔安全区适配**：
  - 挂载在 Activity 根级 edge-to-edge 浮层，横竖屏 100% 铺满物理屏幕无白边，常驻 HUD 工具轨自动计算并避让全面屏前置摄像头打孔与圆角安全区；
  - 旁观态支持双指缩放与平移查看细节；点击「接管」后整块手机屏变身高精度触控板，支持原生软键盘直接打字注入；退出全屏或切 BOT 时自动兜底交还控制权。
- **人机协作求助（`NEED_HUMAN`）与零明文密码箱（Vault）**：
  - 当 PC 端 BOT 遇到验证码、人机校验或敏感登录而主动发起 `NEED_HUMAN` 求助时，手机第一时间弹出高优通知，点击直达该 BOT 虚拟屏接管；
  - 集成站点密码箱（Vault）管理与调用审计，手机端仅配置账号与登录方式，**密码明文绝不离开宿主机 Vault 进程**，填入时由宿主机直接合成按键注入虚拟屏。

---

## 多 BOT 通信与群聊协作

QuayBot 通过同源鉴权通道 `/botmode/api/...` 深度集成 `dsh-quay-bot` 插件（宿主机未安装时支持在 BOT 页一键安装最新版），将单 Agent 对话升级为可编排的多 BOT 团队工作空间：

- **独立 BOT 身份与能力配置**：
  - 支持按分组管理多个 BOT，每个 BOT 可独立配置专属工作目录、角色系统指令（`instructions`）、独立模型与推理强度（`provider / model / reasoningEffort`）、独立工具审批策略，以及主会话 + 多子会话槽位（`primary` / `child`）与历史归档。
  - 每个 BOT 拥有 12 字段云端同步的原生动态形象（100% Compose `Canvas` 渲染，支持 3D 旋转、黏土/毛绒材质、15 种程序化表情与轨迹驱动状态切换）。
- **多 BOT 群聊房间（Room）**：
  - 支持创建多成员协作群聊，配置房间目标（`purpose`）、共享工作目录与协作备注；
  - 支持 **自动协作（`auto`）** 与 **主控调度（`leadBotId`）** 模式，实时同步当前发言 BOT 集合（`speakingBotIds`）、成员独立头像消息流、群聊运行状态与 `needsYou` 人工介入标记，可随时插话引导、暂停或停止整场讨论。
- **高优待办中枢、定时例程与产物双向流通**：
  - 统一聚合所有 BOT 与群聊的 **工具审批（`BOT_APPROVAL`）**、**向用户提问（`BOT_QUESTION`）** 与 **虚拟屏接管申请（`BOT_TAKEOVER`）**，通过独立高优通知渠道推送；待办处理完毕后按 `dedupKey` 精确自动清除通知栏提醒；
  - 支持为单个 BOT 配置 Cron 定时例程（Routine）自动巡检执行；
  - 内置网关产物收发面板：在线预览 Markdown / 代码 / 图片、单文件流式下载与通知栏进度追踪、一键导出多文件 ZIP（含 `manifest.json`），以及从手机本地选文件直接上传发送给指定 BOT。

---

## Remote 模块端到端加密策略

面向跨公网、跨 NAT 的远程连接场景（含自建网关与 **QuayRemote** 中转服务），QuayBot 的 `net/` 与 `quayremote/` 模块实现了完整的 **E2EE v2 零信任端到端加密协议**（纯标准 JCA 实现，零第三方密码库依赖，与网关逐字节兼容）：

```mermaid
sequenceDiagram
    autonumber
    participant App as QuayBot 客户端
    participant Relay as 中转网关 / Worker（不可信）
    participant Host as 远端 DSH 宿主机

    App->>Host: GET /__dsh/handshake（经中转透传）
    Host-->>App: serverPubKey(P-256 SPKI), nonce, kid, tunnelId, proto=v2
    Note over App: 生成临时 ECDH P-256 密钥对<br/>计算共享密钥 + Bind Proof (HMAC-SHA256)<br/>HKDF-SHA256 派生 c2s / s2c 双密钥
    App->>Host: POST /__dsh/bind（cpk + Bind Proof，明文密钥/密码永不上网）
    Host-->>App: 验证通过，签发 16B 会话 sid
    Note over App,Host: 后续全部 HTTP (/__dsh/e2e) 与 WS (/__dsh/ws) 均为 AES-256-GCM 密文帧
    App->>Relay: [Header(6B) | Ciphertext | GCM Tag(16B)] (AAD 绑定 tunnelId+sid+dir)
    Relay-->>Host: 盲转发密文帧（无法解密/篡改/跨隧道重放）
```

### 加密与鉴权核心机制

| 安全维度 | 具体策略与实现 |
|---|---|
| **密钥协商与前向安全** | 每次会话动态生成临时 **ECDH P-256 (`secp256r1`)** 密钥对完成协商，经 **RFC 5869 HKDF-SHA256** 派生相互独立的上下行 256-bit 会话密钥（`c2sKey` / `s2cKey`）。 |
| **帧级认证加密与防重放** | 所有业务帧采用 **AES-256-GCM**（128-bit 认证标签 + 12B 单调序列号 Nonce）；接收端维护 `ReplayWindow(1024)` 滑动窗口，严防重放与乱序注入。 |
| **v2 隧道强域分离** | 每台网关唯一的 `tunnelId` 强制绑定进握手上下文（`dsh-remote/v2/bind*`）、HKDF `info`（`dsh-remote/v2/keys`）及**每一帧的 AES-GCM AAD**（`tunnelId \|\| 0x00 \|\| c2s/s2c`），不同设备/隧道间密文与密钥完全隔离。 |
| **全协议透明密文隧道** | `E2eHttpInterceptor` 自动将全部 HTTP RPC 封装为长度前缀密文帧走 `POST /__dsh/e2e`（支持流式增量解密）；`E2eWebSocket` 将 `/api/remote.mux` 会话流与 `/gw/ws/screens/...` 虚拟屏视频/键鼠流全部封装进 `wss://<gateway>/__dsh/ws`，中转节点全程“盲转发”。 |
| **三种零明文认证方式** | ① **PSK 扫码直连（`#k=`）**：HMAC-SHA256 绑定证明，支持服务端下发加密 `renew` 帧在线无感轮换 PSK 并加密落盘；<br/>② **零知识连接密码**：客户端本地执行 **PBKDF2-HMAC-SHA256（100,000 次迭代，盐值 `dsh-e2e-pw:<tunnelId>`）** 派生 32B 密钥后再发 HMAC 证明，**明文密码永不触网**；<br/>③ **QuayRemote 账号免密票据**：登录中转账号（支持邮箱验证码 / GitHub OAuth 深链回调）发现名下设备，以短时一次性 `ticket` 派生 `SHA-256(ticket)` 完成绑定，过期或 401 时底层自动续票重绑。 |
| **本地静态加密与隔离** | 网关注册表、PSK、Token、SSH 私钥与本地缓存均经 **Android Keystore (`AES256-GCM`)** 驱动的 `EncryptedFile` 加密落盘；SSH 私钥仅在握手瞬间临时解密并立即销毁，主机密钥采用 **TOFU** 固定校验；内置 WebView（Mermaid / KaTeX）100% 离线零外网请求。 |

---

## 更多原生能力

- **桌面级 Agent 对话与控制面**：会话文件夹、置顶、归档、本地加密缓存 `0ms` 秒开；流式回复、可调思考强度（Thinking Effort）、代码 Diff 与交付物卡片、运行中 **插话（Interject）/ 排队（Queue）** 双通道输入、`/` 斜杠指令与 Skill 浮层。
- **手机本机自托管 DSH**：支持在非 Root 手机上通过 PRoot + Ubuntu/Node 分层整包（支持大陆多镜像源自动回退 + SHA-256 校验）直接运行本机 DSH，并可选按需授权无障碍/通知读取等非 Root 控机 MCP 工具。
- **Codex 远程 CLI（SSH）**：在「添加主机 → Codex 远程 CLI」填写 SSH 凭证即可连接远端 `codex app-server`；客户端自动探测并幂等拉起远端 app-server、经 SSH 回环转发建立 JSON-RPC/WebSocket 连接，复用远端 Codex 登录态与线程。支持在高级选项配置远端模型目录与推理档位、项目工作区/CWD 会话分组，以及启动 app-server 时注入 `KEY=VALUE` 环境变量（如模型提供商要求的 `MEAPI_API_KEY`）。会话页面沿用 DSH 链接会话的同一套聊天界面，在其上增加 Codex 数据源/动作适配（流式回复、工具输出、执行/文件修改审批、左侧历史会话与主机切换）。需要远端 Codex CLI 支持 `app-server --listen ws://` 与 `--ws-auth capability-token`。
- **Antigravity 远程 CLI（SSH + ACP）**：在「添加主机 → Antigravity 远程 CLI」填写 SSH 凭证即可经 SSH 长驻通道启动远端 `agy acp`（Agent Client Protocol stdio）。复用统一聊天页与工作轨迹过程组，支持远端会话列表/CWD 分组、历史会话回放、模型与执行模式切换、工具调用审批；需要远端已安装 Antigravity CLI（`agy`）并先执行 `agy login`。
- **通知、流体云与自动更新**：
  - 轻量前台保活服务（`DshKeepAliveService`）防止熄屏断联，支持任务完成/中断/报错/审批/提问与 BOT 待办分级推送；适配 Android 16 / ColorOS 流体云实况胶囊；
  - 内置 **GitHub Releases 客户端更新检查模块**（`update/`），启动与后台周期自动检测最新发布包，发现新版即推送系统通知并弹出应用内更新框，支持镜像加速下载、APK 魔数/SHA-256 校验与一键调起安装。

---

## 连接方式对比

QuayBot 支持四种互补接入方式，覆盖局域网、家庭宽带、跨公网与无 PC 独立运行场景：

| 连接模式 | 适用场景 | 公网端口 | 传输与安全机制 |
|---|---|---|---|
| **Remote Gateway（E2EE v2）** | 跨公网远程访问、扫码直连、QuayRemote 多设备中转 | **不需要**（通过中转或反代） | ECDH P-256 + HKDF-SHA256 + AES-256-GCM 全流量密文帧 + `tunnelId` 域分离；支持 PSK 轮换 / 零知识口令 / 账号免密票据 |
| **SSH 托管隧道** | 家用主机、NAT 后工作站、仅开放 SSH 的服务器 | **不需要**（仅需 SSH） | JSch SSH + 本地 `127.0.0.1:<localPort>` 转发；自动探测并幂等拉起 `dsh web`；TOFU 主机密钥固定 + 5 腿诊断 |
| **直连网关（TLS / 内网）** | 内网部署或自建 Caddy / Nginx TLS 反向代理 | 可选（内网或 TLS 反代） | HTTP + WebSocket（`/api/remote.mux`）直连 + Host Fence；启动 token 仅内存兑换 Cookie，绝不落盘 |
| **本机自托管 DSH** | 身边没有电脑，直接在手机本地运行 Agent 与虚拟浏览器 | **不需要**（纯本机回环） | 本机 PRoot 容器运行 DSH + 内置 `127.0.0.1` 虚拟浏览器 MCP 网关 + 可选省电模式 |

> **自托管 QuayRemote 中继服务**：App 默认连接 `https://quaybot.cc.cd`。若使用开源 `dsh-remote` 自建中继，可在 **设置 → 系统与存储 → 中继服务地址（QuayRemote）** 填写服务根地址（如 `https://remote.example.com`）并保存；修改后重新用中转账号登录即可连接自托管账号下的设备。底层配置存放在 `SharedPreferences("dsh-remote")` 的 `quay_remote_base_url` 键中（默认值即官方地址）；设置页不可用时也可通过代码层 `vm.setQuayBaseUrl(url)` 修改。登录中转账号后，若账号下只有一台设备，App 会自动换取免密票据并直接连接；多设备时展示设备列表手动点选。账号托管模式下扫码与「粘贴启动 URL + token」入口已从添加主机菜单中移除（底层 E2EE 协议保持不变）。

---

## 系统架构

```mermaid
flowchart LR
    subgraph Android["QuayBot (Android / Jetpack Compose)"]
        UI["Compose UI\n对话 · BOT 群聊 · PC 虚拟屏 · 内置浏览器 · 设置"]
        VM["GatewayViewModel & LiveSession\n事件 Reducer · 通知/流体云 · 自动更新"]
        NET["安全传输层\nE2eSession (E2EE v2) · E2eHttp/WS · DshMux · SSH"]
        LOCAL["本机能力层\nLocalDsh (PRoot) · AndroidBotScreen (WebView+MCP) · DeviceMCP"]
        SEC["安全存储\nAndroid Keystore (AES256-GCM) · TOFU known_hosts"]
        UI <--> VM
        VM <--> NET
        VM <--> LOCAL
        VM <--> SEC
    end

    subgraph Transport["加密传输链路"]
        E2EE["Remote E2EE v2 隧道\n/__dsh/e2e · /__dsh/ws（中转盲转发）"]
        SSH["SSH 托管隧道\nJSch -> 127.0.0.1 回环"]
    end

    subgraph Host["远端 PC / 服务器 DSH 宿主机"]
        DSH["dsh web\n/api/remote.mux · /api/*"]
        BOT["dsh-quay-bot 插件\n/botmode/api/* · 多 BOT 群聊 · Vault · 产物"]
        VSC["PC BotScreen 网关\nLinux / WSL2 / macOS VM · DSH1 增量流"]
        DSH <--> BOT <--> VSC
    end

    NET --> E2EE --> DSH
    NET --> SSH --> DSH
```

<details>
<summary><strong>源码目录与通信协议</strong></summary>

```text
app/src/main/java/com/dsh/remote/
├── botscreen/   手机端内置虚拟浏览器网关（AndroidBotScreenServer、ChromiumBotBrowserSurface、
│                AndroidBrowserMcpHandler、BotScreenLeaseLock、Dsh1TileEncoder、L1/L2 冻结调度）
├── net/         E2eCrypto（ECDH P-256 + HKDF-SHA256 + AES-256-GCM）、E2eSession、E2eHttpInterceptor、
│                E2eWebSocket、DshMux（/api/remote.mux 多路复用）、DshRpc、GatewayHttpClient
├── quayremote/  QuayRemote 中转账号登录、设备发现与免密票据签发/自动续期
├── ssh/         SshSession（JSch）、SshTunnelConnector、LocalForwarder、RemoteDshBootstrap、KnownHostsStore
├── gateway/     LiveSession、ChatTranscript、BotModeClient/Models（BOT 团队、群聊、Vault、产物）、SessionCache
├── localdsh/    本机自托管 DSH（PRoot 引擎、分层整包镜像下载与 SHA-256 校验、LocalDshService）
├── device/      非 Root 手机控机 MCP 桥接（无障碍/通知读取/系统工具、悬浮状态条）
├── download/    产物下载队列、速率/ETA 估算、SAF 目录与本地打开
├── notify/      DshKeepAliveService（后台连接保活）、DshNotificationManager（分级通知渠道）
├── island/      Android 16 / ColorOS 流体云实况胶囊发布与仲裁
├── update/      GitHub Releases 更新检查器、多源镜像 APK 下载校验与安装器调起
├── store/       SecureGatewayStore（Android Keystore + EncryptedFile）
└── ui/          GatewayViewModel、Compose 界面（对话、群聊、PC 虚拟屏、内置浏览器、3D Bot 形象、设置）
```

**通信协议**：WebSocket 多路复用帧采用 `open` / `item` / `end` / `cancel`；会话流走 `session/follow`，交互卡片走 `session/projections`，BOT 协作走 `/botmode/api/*`，虚拟屏采用 `DSH1` 增量瓦片帧；当启用 Remote E2EE v2 时，全部 HTTP 与 WebSocket 负载自动经 AES-256-GCM 密文帧封装传输。

</details>

---

## 快速开始

### 直接安装发行版

前往 [GitHub Releases](https://github.com/kdczyz/dsh-quaybot/releases) 下载对应平台安装包（每次 `v*` 发行版自动同步构建 Android 与三端桌面安装包）：

- **Android 客户端**：下载 `QuayBot-<ver>.apk`（无混淆完整包，支持应用内自动检测与更新）及 `QuayBot-<ver>.apk.sha256`。
- **acdRemote 桌面端（来自独立仓库 [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote)）**：
  - **macOS（arm64 / x64）**：`acdRemote-<ver>-mac-<arch>.dmg` / `.zip`（若为 ad-hoc 本地签名版本，首次打开如提示“无法验证开发者”，可执行 `xattr -cr /Applications/acdRemote.app` 后启动）；
  - **Windows（x64）**：`acdRemote-<ver>-win-x64-setup.exe`（安装器） / `-portable.exe`（便携版）；
  - **Linux（x64）**：`acdRemote-<ver>-linux-x86_64.AppImage` / `amd64.deb`；
  - **校验文件**：`SHA256SUMS-acdRemote.txt`。
- **手机端本机 DSH 预构建整包（独立仓库 [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone)）**：本仓库仅构建 QuayBot 与 acdRemote，本机 DSH 分层整包已迁移至 [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone) 定时构建与发布，滚动下载清单地址：[`https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json`](https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json)。

### acdRemote 源码运行与打包

```bash
git clone https://github.com/kdczyz/acdRemote.git
cd acdRemote
npm install
npm test                    # 运行单元测试
npm run electron            # 以桌面窗口 + 系统托盘模式启动
npm run desktop:build:mac:local # 本机 macOS ad-hoc 测试包
npm run desktop:build:win   # Windows NSIS / Portable
npm run desktop:build:linux # Linux AppImage / deb
```

更多细节见 [`kdczyz/acdRemote` README](https://github.com/kdczyz/acdRemote#readme)。

### Android 源码构建

- **环境要求**：JDK 17+（CI 使用 JDK 21）、Android SDK 34（`minSdk 26` / Android 8.0+）、仓库内置 Gradle Wrapper。

```bash
git clone https://github.com/kdczyz/dsh-quaybot.git
cd dsh-quaybot
echo "sdk.dir=$HOME/android-sdk" > local.properties

# 运行单元测试
./gradlew :app:testDebugUnitTest

# 构建统一发行版 APK（无混淆）-> dist/QuayBot-1.1.8.apk
./gradlew :app:assembleRelease
```

如需使用自有正式签名，请在项目根目录创建 `keystore.properties`（已加入 `.gitignore`）：

```properties
storeFile=/absolute/path/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

> [!NOTE]
> 需要部署远端宿主机或反代？开箱即用的初始化脚本、`systemd` / `launchd` 服务单元与 `Caddyfile` 模板均位于 [`server/`](./server/) 目录。

---

## 技术栈

- **语言与界面**：Kotlin `2.0.20`、Jetpack Compose（BOM `2024.09.02`）、Material 3
- **网络、加密与 SSH**：OkHttp `4.12.0`（HTTP + WebSocket）、标准 JCA（ECDH P-256 / HKDF-SHA256 / AES-256-GCM / PBKDF2）、JSch `0.2.17`
- **并发与序列化**：Kotlinx Coroutines `1.8.1`、Kotlinx Serialization JSON `1.7.2`
- **安全存储与扫码**：AndroidX Security Crypto（`EncryptedFile` / Android Keystore）、ZXing Core + CameraX

---

## 相关文档

- [构建与部署指南](./docs/BUILD.md)
- [对话工作步骤的显示档位（简洁/标准/详细/不展示工具调用）](./docs/CHAT-TRANSCRIPT-DISPLAY.md)
- [深浅色主题（深色 / 浅色 / 跟随系统，切换不重建 Activity）](./docs/THEME-DARK-MODE.md)
- [Bot 形象模块（Image-bot / Grok 引擎）](./docs/BOT-AVATAR.md)
- [逐轮故障复盘（真机日志 → 根因 → 修法）](./docs/DELIVERY.md)
- [会话菜单 API 映射](./docs/SESSION-MENU-API-MAPPING.md) / [设置 API 映射](./docs/SETTINGS-API-MAPPING.md)
- [`kdczyz/acdRemote`](https://github.com/kdczyz/acdRemote) — 独立仓库：三端桌面聚合中继宿主机客户端（发版时由本仓库 CI 自动联编并同步发布）
- [`kdczyz/dshphone`](https://github.com/kdczyz/dshphone) — 独立仓库：手机端（本机 DSH）预构建分层整包定时构建与发布（滚动标签 `local-dsh-latest`）
- [`server/`](./server/) — 远端初始化脚本、`launchd` / `systemd` 单元与 `Caddyfile`

---

## 参与贡献与开源协议

欢迎提交 Issue 或 Pull Request！反馈问题时请附上 DSH 版本、连接模式（Remote E2EE / SSH / 本机 DSH）及复现步骤，提交前请确保 `./gradlew :app:testDebugUnitTest` 全部通过。

本项目基于 **MIT License** 开源，完整条款见 [LICENSE](./LICENSE)。
