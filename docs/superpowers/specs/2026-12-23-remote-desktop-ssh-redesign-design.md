# Quay Antigravity & Codex 桌面版 SSH 远程连接重构设计

- **日期**：2026-12-23
- **状态**：Ready for Approval（已完成独立评审与决策定稿，待用户最终确认）
- **范围**：QuayBot Android 客户端（`com.dsh.remote.ssh`、`com.dsh.remote.codex`、`com.dsh.remote.antigravity`、`com.dsh.remote.ui`、`com.dsh.remote.notify`、`com.dsh.remote.island`、`com.dsh.remote.gateway`）

---

## 1. 背景与核心意图（Intent & Why）

当前 Quay 的两套 SSH 远程连接（[CodexClient.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/codex/CodexClient.kt)、[AntigravityAcpClient.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/antigravity/AntigravityAcpClient.kt) 及对应 Controller/Screen）存在三大根本痛点：

1. **连接不稳定**：
   - SSH 长连接与传输层各自为战，缺少统一的探活、前后台唤醒检测、MOTD/rc 输出隔离与 Android 前台保活服务联动；切后台、切网络或远端进程重启后经常假死、断流或无限转圈。
   - `ConnectionTester` 对 Codex/Antigravity 只有单步总捕获，无法做分腿诊断。
2. **与桌面端会话不同步、状态不一致**：
   - **Codex**：Quay 目前在 `~/.quay-codex/` 独立拉起 `codex app-server --listen ws://127.0.0.1:<randomPort> --ws-auth capability-token`，与远端 Codex Desktop / `codex agents` 使用的共享控制套接字 `~/.codex/app-server-control/`（`--listen unix://`）完全隔离。两个 app-server 进程不共享内存中的活跃 turn、流式 delta、审批请求与队列状态，Quay 只能每 2.5s 轮询 `thread/list` 与 `loadThreadSnapshot` 猜测桌面端是否在跑。
   - **Antigravity**：Quay 目前经 SSH stdio 运行 `agy acp`（CLI 的 ACP 适配层），而官方 Antigravity Desktop 的 SSH 远程连接完全不走 `agy acp`，而是连接常驻 `language_server` 的 ConnectRPC HTTP+JSON 接口。走 `agy acp` 直接导致：`session/load` 会杀掉正在运行的流 goroutine、`session/list` 不带运行状态（被迫每 3s 走 SSH 查 SQLite `conversation_summaries.db`）、桌面版数据目录缺少 CLI OAuth token 文件导致鉴权报错、无法使用原生会话管理接口。
3. **Quay 功能模块适配不完全**：
   - [CodexChatScreen.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/codex/CodexChatScreen.kt) 与 [AntigravityChatScreen.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/antigravity/AntigravityChatScreen.kt) 虽然套了 `ChatReplicaScreen` 外壳，但大量回调为空实现：会话置顶/重命名/分支/归档/删除、工作区管理、`/` 指令与 Skill、运行中排队/插话、右侧文件/终端/产物/用量统计、历史分页加载、系统通知与流体云（Island）、本地加密缓存秒开等模块均未对齐 DSH 主连接。

**目标定位**：复刻并对齐官方 **Antigravity Desktop** 与 **Codex Desktop** 的原生 SSH 连接与控制协议，使手机端 Quay 与远端桌面端**接入同一个远端守护进程与实时事件流**，同时补齐 Quay 全套原生交互与系统级保活/通知模块。

---

## 2. 目标、非目标与反目标

### Goals（必须达成）
- **G1 桌面级实时会话同步**：
  - Codex：手机与远端 Codex Desktop 共享同一个 `app-server` 控制套接字，实时互通流式输出、运行态、审批/提问（任一端处理，另一端即时消失）、排队、会话重命名/置顶/归档/分支/删除、模型/推理档位。
  - Antigravity：优先挂载远端正在运行的 Antigravity Desktop `language_server`（`hub_*.json`）；桌面端未启动时按官方规范拉起同数据目录的常驻 `language_server`（`--app_data_dir antigravity --persistent_mode --workspace_id agy-hub-ssh`），实时互通流式步骤、审批/交互、会话元数据与模型/模式。
- **G2 工业级连接稳定性**：
  - 统一 SSH 弹性底座：随机帧头隔离 shell profile/MOTD 噪声、JSch + 应用层双重心跳、前后台 8s 唤醒探活、指数退避自动重连（稳定运行 60s 重置重试预算）、桌面端重启后自动重新发现端口与凭证、接入 `DshKeepAliveService` 前台保活、5 腿连接诊断。
- **G3 Quay 原生模块与 DSH 对齐**：
  - 在 `ChatReplicaScreen` 体系下补齐会话 CRUD、工作区管理、`/` 指令与 Skill、排队/插话、右侧文件/终端/产物/用量、系统通知 + 流体云（Island）、本地加密快照缓存秒开。
- **G4 零回归与平滑兼容**：
  - 不影响现有 DSH（Gateway/E2EE v2/SSH/Local）与 BOT 模式；老版本远端 Codex CLI（无 `unix://` / `proxy`）或仅安装 `agy` CLI 无桌面版 `language_server` 的主机提供明确降级模式与清晰状态提示。

### Non-Goals（本阶段不做）
- 不实现 Antigravity 桌面版独有的远端浏览器视图推流 / Computer Use 远控桌面（桌面端 CUA 仍属 DSH 虚拟屏或独立议题）。
- 不实现 Codex Desktop 的内置语音实时通话（`thread/realtime/*`）与云端任务（Codex Cloud）。
- 不通过 WebView 嵌入官方 Antigravity Hub Web UI，保持 100% 原生 Jetpack Compose 体验。
- 不修改远端官方桌面客户端本体代码或注入非官方插件。

### Anti-Goals（即便技术上能跑通也视为失败）
- **AG1 禁止破坏桌面端正在运行的任务**：手机连接、重连或切换会话时，绝不能重启远端桌面守护进程或杀掉正在运行的会话流（如旧 `agy acp` 的 `session/load` 行为）。
- **AG2 禁止明文凭证泄漏**：CSRF token、SSH 密码、私钥、OAuth token 严禁写入日志、错误横幅或未加密存储；继续严格复用 Android Keystore `EncryptedFile` 与 TOFU `known_hosts`。
- **AG3 禁止靠高频 SSH shell 轮询冒充同步**：正常桌面原生协议下，活跃会话的流式输出与运行态必须由服务端实时推送（WS push / Connect streaming），不得再每 3s 起 SSH 子进程查 SQLite。
- **AG4 禁止退化成独立割裂页面**：必须复用 Quay 现有 `ChatReplicaScreen`、`LeftSidebar`、`RightSidebar`、`ModelSelectorSheet`、`DshProcessGroupRow`、`AgentApprovalCard`、`DshCardView` 与主题系统。

---

## 3. 约束条件（Constraints）

- **运行环境**：Android 8.0+（Kotlin 2.0 / Jetpack Compose / Material 3），SSH 传输复用项目已有 JSch（`SshSession` + `LocalForwarder`），HTTP/WS 复用 OkHttp，序列化复用 `kotlinx.serialization.json`。
- **远端目标平台**：支持 Linux（x64/arm64，如 Ubuntu Desktop/Server）与 macOS（Apple Silicon/Intel）上的官方 Codex Desktop / CLI 与 Antigravity Desktop / `agy`。
- **主机安全边界**：
  - 严格沿用 TOFU `KnownHostsStore` 与临时落盘即删私钥机制。
  - 所有远端探测/引导脚本均采用 `RemoteShell.shQuote` 防注入，且遵循 `umask 077`。
- **数据目录与账号**：
  - Antigravity 桌面版默认使用 `~/.gemini/antigravity`（`--app_data_dir antigravity`）；支持用户在高级选项中显式覆盖（如 `antigravity-ide` / `antigravity-cli`）。
  - **旧主机自动迁移（用户已确认）**：旧版 `GatewayRegistry` 已落盘 `antigravityUseDesktopData = false` 的既有 Antigravity 主机，升级后在首次解码/迁移时**自动升级为桌面版模式**（`antigravityAppDataDir = "antigravity"`，引入显式版本标记位避免反复覆盖用户后续手动切回 `antigravity-cli` 的选择）。
  - Codex 默认沿用 `${CODEX_HOME:-$HOME/.codex}`，启动守护进程前加载登录 shell profile、`~/.config/environment.d/*.conf` 及用户自定义环境变量。

---

## 4. 方案比选（Approaches）

| 方案 | 核心思路 | 优点 | 权衡与代价 |
|---|---|---|---|
| **方案 A（已选）** | **双端全原生复刻官方桌面协议 + 共享弹性 SSH 底座 + 全模块原生补齐**（Codex 走 `unix://` 共享 daemon + `app-server proxy` WS；Antigravity 走 `language_server` 发现/常驻 + ConnectRPC HTTP+JSON/Streaming，旧 CLI 仅作可选降级） | 一次性根治连接不稳定、桌面不同步、功能不全三大痛点；手机与桌面连入同一远端守护进程，零轮询实时同步，100% 原生 Compose 体验 | 工程量最大，尤其 Antigravity ConnectRPC 的 protobuf-JSON 字段需基于官方二进制/测试逐项核准 |
| **方案 B** | Codex 全原生，Antigravity 混合双轨（ConnectRPC 管元数据 + ACP 管对话/兜底） | 短期风险较低，纯 CLI 服务器开箱可用 | 长期维护两套 Antigravity 协议，ACP 路径仍无法解决桌面实时流同步与 `session/load` 杀流 |
| **方案 C** | Codex 全原生，Antigravity 用 WebView 嵌套官方 `language_server` Hub Web UI | Antigravity 协议适配成本接近零 | 与 Quay 原生 Compose 体系彻底割裂，无法接入侧栏/通知/流体云/原生输入栏，手机竖屏体验差 |

**选型结论**：用户已明确选择 **方案 A**。为兼顾少数仅安装旧版 CLI 的远端主机，在方案 A 的抽象传输接口下保留**显式降级通道**（Codex 旧版 `ws://127.0.0.1:<port>`、Antigravity 旧版 `agy acp`），并在 UI 状态胶囊中清晰标示「桌面直连 / 常驻守护 / CLI 兼容降级」，主路径 100% 走官方桌面协议。

---

## 5. 总体架构设计

```mermaid
flowchart TB
    subgraph UI["Quay 原生 Compose 层（复用 ChatReplicaScreen）"]
        CS["CodexChatScreen"]
        AS["AntigravityChatScreen"]
        RS["RightSidebar: 轨迹 / 文件 / 终端 / 产物 / 用量"]
        LS["LeftSidebar: 项目分组 / CRUD / 搜索 / 缓存秒开"]
        SYS["Android 系统层: DshKeepAliveService / 通知 / 流体云 Island"]
    end

    subgraph CTRL["会话控制与状态归约层"]
        CC["CodexChatController\n(50ms 流式节流 + 本地快照缓存)"]
        AC["AntigravityChatController\n(50ms 流式节流 + 本地快照缓存)"]
        BRIDGE["RemoteAgentBridge\n(统一运行态/待办/通知/Island 上报接口)"]
    end

    subgraph PROTO["官方桌面协议客户端层"]
        CP["CodexAppServerClient\n(JSON-RPC 2.0 over WS)"]
        AP["AntigravityLsClient\n(ConnectRPC Unary + Server-Streaming)"]
        ACL["Legacy Fallback\n(Codex WS-Port / Antigravity ACP)"]
    end

    subgraph SSH["共享弹性 SSH 底座 (com.dsh.remote.ssh)"]
        SM["ResilientSshManager\n(状态机 / 8s 唤醒探活 / 指数退避 / 60s 稳定窗口)"]
        MF["MarkerFraming\n(随机帧头隔离 MOTD/rc 噪声)"]
        WSB["SshExecSocketBridge\n(ExecStream ↔ Loopback Socket)"]
        LF["LocalForwarder\n(Loopback ↔ Remote 127.0.0.1:port)"]
        FS["RemoteFileOps & SshPtyTerminal\n(公共 SSH 文件/目录/附件/终端)"]
    end

    UI <--> CTRL
    CTRL --> BRIDGE --> SYS
    CC --> CP
    AC --> AP
    CP -.-> ACL
    AP -.-> ACL
    CP --> WSB --> SM
    AP --> LF --> SM
    SM --> MF
    RS --> FS --> SM
```

---

## 6. 核心模块详细设计

### 6.1 共享弹性 SSH 底座（`com.dsh.remote.ssh`）

解决所有「连接不稳定」的共性根因，Codex 与 Antigravity 共用同一套传输治理：

1. **统一连接状态机（`RemoteConnectionPhase`）**：
   - `DISCONNECTED` → `SSH_CONNECTING` → `BOOTSTRAPPING`（探测/复用/拉起远端守护进程） → `TUNNELING`（建立代理桥或端口转发） → `HANDSHAKING`（WS initialize 或 `/healthz` + `GetAuthStatus`） → `CONNECTED`
   - 异常转移：`DEGRADED`（探活超时）→ `RECONNECTING(attempt, maxAttempts, nextDelayMs, reason)` → 成功后无感恢复当前会话与订阅流。
2. **随机帧头隔离（`MarkerStreamFilter`）**：
   - 复刻官方 Codex `ssh-websocket-v0`（8 字节随机二进制帧头）与官方 Antigravity `bootstrapProtocol.js`（24 字符 hex marker `<marker> <EVENT> <payload>`）。
   - 远端 shell 在加载 `~/.profile` / `~/.bashrc` / `~/.zshrc` 产生任意 MOTD 或警告文本时，帧头之前的所有噪声字节被严格丢弃，彻底消除 JSON 解析错乱与 WebSocket 握手被污染的问题。
3. **双层保活与唤醒探活**：
   - **传输层**：JSch `serverAliveInterval = 15_000ms`、`serverAliveCountMax = 3`，TCP KeepAlive 开启；大缓冲区 `max_input_buffer_size = 16MB`。
   - **应用层**：
     - Codex：OkHttp WebSocket `pingInterval = 20s` + 空闲超时检测。
     - Antigravity：定时 `GET /healthz`（每 25s）+ 流式连接 EOF 即时触发健康探测。
   - **前后台唤醒（对齐官方 Antigravity `RESUME_CHECK_TIMEOUT_MS = 8000`）**：
     - App 回到前台时，不再盲目断开重连，而是先发一次 **8 秒超时** 的轻量探活（Codex 发轻量 RPC / WS ping 校验；Antigravity 发 `GET /healthz`）；探活成功则仅补齐断档事件，失败才立刻触发 `preserveSession = true` 重连。
   - **指数退避与稳定窗口（对齐官方 `RemoteManager`）**：
     - 退避序列：`1s → 2s → 4s → 8s → 15s → 30s`（最多自动尝试 10 次，用户点横幅随时重置立即重试）。
     - 若连接稳定持续 ≥ 60s，下次断线自动重置重试计数。
   - **Android 前台保活服务联动**：
     - 将 `ConnectionKind.CODEX` 与 `ConnectionKind.ANTIGRAVITY` 接入现有的 [DshKeepAliveService.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/notify/DshKeepAliveService.kt)，只要远端有活跃连接或运行中任务，保持前台服务存活，防止切后台 30 秒被系统冻结断联。
4. **桌面版环境加载与路径探测（`RemoteEnvPrelude`）**：
   - 统一加载 POSIX profile + `~/.config/environment.d/*.conf`（systemd user env）+ 用户自定义 `KEY=VALUE`。
   - 同时扫描 CLI 路径、macOS `.app` 内置路径与 Linux 桌面安装包路径。
5. **分腿诊断（升级 [ConnectionTester.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/gateway/ConnectionTester.kt)）**：
   - **Codex 5 腿**：① SSH 认证 → ② 远端 Codex 路径与版本 → ③ 共享控制守护进程状态（复用桌面 / 新拉起 / 旧版降级） → ④ `app-server proxy` 隧道与 WebSocket 升级 → ⑤ JSON-RPC `initialize` 与模型/线程读取。
   - **Antigravity 5 腿**：① SSH 认证 → ② `language_server` 定位（挂载运行中桌面 Hub / 复用常驻 SSH LS / 新拉起 / ACP 降级） → ③ SSH 本地转发与 `/healthz` → ④ CSRF 鉴权与 `GetAuthStatus` → ⑤ `ListConversations` + `ListAvailableModels`。

---

### 6.2 Codex 桌面版 SSH 协议重构（`com.dsh.remote.codex`）

完整复刻官方 Codex Desktop（`/usr/lib/chatgpt/resources/app.asar` 中的 `ssh-websocket-v0`）架构：

#### 1. 远端引导与桌面共享守护进程
- **二进制定位优先级**：用户配置路径 → `PATH` (`codex`) → 常见包管理器目录（nvm/fnm/pnpm/bun/volta/homebrew/local）→ 桌面版内置路径（`/usr/lib/chatgpt/resources/codex`、`/Applications/Codex.app/Contents/Resources/codex`、`/Applications/ChatGPT.app/Contents/Resources/codex`）。
- **共享控制套接字引导（严格对齐官方 `startRemoteAppServer`）**：
  - 探测远端 `codex app-server proxy --help` 与 `--listen unix://` 支持度。
  - 若支持（现代桌面/CLI 版本）：
    1. 优先探测 `${CODEX_HOME:-$HOME/.codex}/app-server-control/` 中控制套接字是否已就绪（或调用 `codex app-server daemon start`）。
    2. 若未运行，按官方启动方式在后台拉起共享守护进程；**绝对不重启正在运行的桌面/共享 app-server（用户已确认）**：
       - 只要远端共享控制套接字已存活，无论 `GatewayEntry.codexEnv` 是否非空或刚刚修改，**绝不自动 kill / 重启**，也不在保存设置时弹窗强迫重启；直接挂载复用现有守护进程，并在连接设置页清晰提示「已接入运行中的桌面 Codex 守护进程；自定义环境变量仅在远端未启动、由 Quay 自行拉起守护进程时生效」。
       ```sh
       (umask 077; mkdir -p -- "${CODEX_HOME:-$HOME/.codex}/app-server-control")
       # 加载 profile + environment.d + 用户自定义 env
       nohup "$CODEX_BIN" -c features.code_mode_host=true app-server --listen unix:// \
         </dev/null >>"${CODEX_HOME:-$HOME/.codex}/app-server-control/app-server.log" 2>&1 &
       ```
    3. 等待控制套接字就绪（最多 15s，失败回传日志尾部 20 行）。
  - 若远端为不支持 `unix://` / `proxy` 的旧版 CLI：自动切换至兼容模式（`--listen ws://127.0.0.1:<port> --ws-auth capability-token`），并在 UI 状态栏标记「旧版兼容模式」。

#### 2. `SshExecSocketBridge`（复刻 `createSshProxyStream`）
- 打开独立 SSH exec 通道，执行：
  ```sh
  printf '<8字节十六进制标记转义>' && exec "$CODEX_BIN" app-server proxy
  ```
- 客户端启动本地 `ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))`（仅接受单次本地回环连接）：
  - 下行协程读取 SSH `ExecStream.input`，扫描并丢弃 8 字节 marker 之前的全部登录噪声字节，之后将原始字节零拷贝转发至本地 Socket 输出流。
  - 上行协程将本地 Socket 输入流直接写入 SSH `ExecStream.output`。
- OkHttp `WebSocket` 连接 `ws://127.0.0.1:<bridgePort>/rpc`，显式设置请求头 `Host: codex-app-server`，禁用压缩（与官方 `perMessageDeflate: false` 对齐），启用 `pingInterval = 20s`。
- 通道任一侧关闭立即联动销毁另一侧并上报 `onDisconnected`，杜绝半开僵尸连接。

#### 3. 完整官方 JSON-RPC 2.0 能力映射（基于 `codex app-server generate-ts` 实测 schema）

| 功能域 | 官方 RPC 方法 / 通知 | 与桌面端同步行为 |
|---|---|---|
| 握手 | `initialize`（`capabilities.experimentalApi = true`）→ `initialized` | 复用桌面端登录态与全部线程 |
| 会话列表与分组 | `thread/list`（分页 + `archived`）、`project/list`、`threadSection/list` | 同步项目分组、归档组、**置顶区（`threadSection`）** |
| 会话 CRUD | `thread/start`、`thread/resume`、`thread/name/set`、`thread/archive`、`thread/unarchive`、`thread/fork`、`thread/delete`、`thread/section/move`、`thread/revert`、`thread/compact/start` | 手机与桌面双向实时同步（监听 `thread/started`、`thread/name/updated`、`thread/archived`、`thread/unarchived`、`thread/deleted`、`thread/project/updated`） |
| 历史与分页 | `thread/turns/list`（`cursor` 向前翻页加载更早历史）、`thread/read` 兜底 | 支持聊天页顶部「加载更早历史」 |
| 对话与实时流 | `turn/start`、`turn/steer`（运行中插话/排队）、`turn/interrupt`；通知：`turn/started`、`turn/completed`、`turn/plan/updated`、`turn/diff/updated`、`thread/queue/changed`、`thread/status/changed`、`thread/tokenUsage/updated` | **零轮询实时同步**桌面端发起或手机发起的每一帧流式输出、计划步骤、文件 diff、队列变更与 Token 用量 |
| Item 流式细粒度 | `item/started`、`item/completed`、`item/agentMessage/delta`、`item/reasoning/summaryTextDelta`、`item/reasoning/textDelta`、`item/plan/delta`、`item/commandExecution/outputDelta`、`item/fileChange/outputDelta`、`item/fileChange/patchUpdated`、`item/mcpToolCall/progress` | 完整接入 DSH 轨迹分组（思考三行滚动、工具、Diff、MCP、计划） |
| 审批与提问 | `item/commandExecution/requestApproval`、`item/fileChange/requestApproval`、`item/permissions/requestApproval`、`item/tool/requestUserInput`、`mcpServer/elicitation/request`、`execCommandApproval`、`applyPatchApproval` + `serverRequest/resolved` | 桌面端弹出的审批/提问手机同步弹出，任一端处理后通过 `serverRequest/resolved` 即时消除 |
| 模型/Skill/配置 | `model/list`、`skills/list`、`thread/settings/update`、`account/read`、`account/rateLimits/read` | `/` 浮层展示远端 Codex Skills 与内置斜杠指令（`/compact`、`/review`、`/fork` 等）；模型/推理档位双向同步 |
| 远端文件与终端 | `fs/readDirectory`、`fs/readFile`、`fs/createDirectory`、`fs/getMetadata`、`fuzzyFileSearch`、`gitDiffToRemote`、`command/exec`（+ `write`/`resize`/`terminate`/`outputDelta`） | 接入右侧「文件」与「终端」Tab；不支持 `fs/*` 的旧版自动回落到公共 SSH 文件/终端模块 |

---

### 6.3 Antigravity 桌面版 SSH 协议重构（`com.dsh.remote.antigravity`）

完整复刻官方 Antigravity Desktop（`/opt/Antigravity-App-arm64/resources/app.asar` 中 `dist/remote/*` + `dist/languageServer.js`）架构：

#### 1. 远端 `language_server` 发现与常驻引导（桌面同步优先）
引导脚本采用官方 `bootstrapProtocol.js` 同款随机 hex marker（`<marker> STATUS ...` / `<marker> READY <json>` / `<marker> ERROR code=... ...`），按严格优先级执行：

1. **优先级 1 — 挂载运行中的桌面版 Hub（`hub_*.json`）**：
   - 扫描 `$HOME/.gemini/<appDataDir>/daemon/hub_*.json`（默认 `appDataDir = antigravity`）。
   - 校验文件属主、解析 `{ pid, httpPort, httpsPort, lsVersion, csrfToken }`，检查 `kill -0 $pid` 且命令行匹配 `language_server` 与 `--app_data_dir <appDataDir>`，且本机 `127.0.0.1:$httpPort/healthz` 返回 `200`。
   - **命中后直接挂载**：此时手机端与正在打开的 Antigravity 桌面端连入的是**同一个内存中的 `language_server` 实例**，会话、流式输出、审批、停止、标题/置顶/归档 100% 实时一致！
2. **优先级 2 — 复用已运行的常驻 SSH `language_server`（`ls_<sha256('agy-hub-ssh')[:16]>.json`）**：
   - 按官方 `discoveryFileNameFor("agy-hub-ssh")` 计算发现文件名，检查 PID 存活与 `/healthz` 健康。
3. **优先级 3 — 启动常驻 `language_server`**：
   - 定位 `language_server` 二进制：用户配置路径 → 桌面安装包（`/opt/Antigravity-App-*/resources/bin/language_server`、`/Applications/Antigravity.app/Contents/Resources/bin/language_server`、`$HOME/Applications/Antigravity.app/...`）→ 官方远程缓存（`$HOME/.antigravity-hub-server/bin/*/language_server`，按 mtime 取最新）。
   - 按官方 `remoteLsArgs.js` + `lsDefaults.js` 参数后台启动：
     ```sh
     nohup "$LS_BIN" \
       --standalone \
       --override_ide_name antigravity \
       --subclient_type hub \
       --override_user_agent_name antigravity \
       --http_server_port 0 \
       --https_server_port 0 \
       --app_data_dir "$APP_DATA_DIR" \
       --api_server_url https://generativelanguage.googleapis.com \
       --cloud_code_endpoint https://daily-cloudcode-pa.googleapis.com \
       --enable_sidecars \
       --persistent_mode \
       --workspace_id agy-hub-ssh \
       </dev/null >>"$HOME/.quay-antigravity/ls.log" 2>&1 &
     ```
   - 轮询等待发现文件写入并通过 `/healthz` 校验，输出 `<marker> READY <discoveryJson>`（含 `mode: "desktop_hub" | "persistent_ls"`）。
4. **优先级 4 — 降级回退（仅当远端无 `language_server` 但存在 `agy` CLI）**：
   - 若远端未安装桌面版也未缓存过 `language_server`，自动回退至保留的 `AntigravityAcpClient`（标记 `mode = "acp_fallback"`，并在设置/连接页提示安装桌面版或缓存 `language_server` 以启用完整桌面同步）。
5. **桌面端开关切换自愈**：
   - **桌面端关闭/重启**：当用户在电脑上关闭或重启 Antigravity 桌面版导致原 `hub_<pid>.json` 进程退出时，健康检查/流中断立即触发重新发现流程，自动切换挂载新进程并保留当前 `conversationId` 上下文。
   - **桌面端后启动切换 `[设计默认决策]`**：若 Quay 先在桌面端关闭时挂载了 `persistent_ls`（`ls_<hash>.json`），随后用户又在电脑上打开了 Antigravity 桌面版，Quay **不做后台周期 SSH 轮询**，而是在 **App 回到前台执行唤醒探活且当前无运行中任务（空闲）时** 顺带检查一次是否出现健康的 `hub_*.json`；若存在则无感切换挂载到桌面 Hub（若当前有运行中任务，推迟至本轮结束后或下次唤醒再切）。

#### 2. ConnectRPC 传输与流式协议（`AntigravityConnectClient`）
- **隧道**：通过现有 `LocalForwarder` 将 `127.0.0.1:<localPort>` 转发到远端 `127.0.0.1:<discovery.httpPort>`。
- **公共请求头**：
  - `Connect-Protocol-Version: 1`
  - `x-codeium-csrf-token: <csrfToken>`
  - `x-antigravity-csrf-token: <csrfToken>`
  - （token 仅存内存，脱敏不打日志）
- **Unary RPC**：`POST http://127.0.0.1:<localPort>/<service>/<Method>`，`Content-Type: application/json`。
- **Server-Streaming RPC（Connect 协议标准帧）**：
  - `POST http://127.0.0.1:<localPort>/<service>/<Method>`，`Content-Type: application/connect+json`。
  - 请求体与响应体均使用 Connect 5 字节信封帧：`[flags: 1 byte | length: 4 bytes big-endian uint32 | UTF-8 JSON payload]`（`flags & 0x02` 表示 `EndStreamResponse`，含可选 `error`；`flags & 0x01` 表示 gzip 压缩，默认不要求压缩以降低移动端开销）。
  - 独立流式 `OkHttpClient`（`readTimeout = 0`），按连接生命周期管理协程取消与断线重订阅。

#### 3. 核心 RPC 与状态归约映射

| 功能域 | ConnectRPC 服务与方法 | 说明 |
|---|---|---|
| 健康与鉴权 | `GET /healthz`、`LanguageServerService/GetAuthStatus`、`FetchUserInfo` | 校验桌面端登录状态，未登录时清晰引导宿主机登录 |
| 会话列表与元数据 | `product.v1.ConversationService/ListConversations`、`GetConversation`、`CreateConversation`、`UpdateConversation`、`DeleteConversation` + `LanguageServerService/GetAllCascadeTrajectories` | **原生支持标题、置顶(`pinned`)、归档(`archived`)、星标(`starred`)、实时 `runState`（`RUN_STATE_IDLE/RUNNING/CANCELLING`）与删除**，彻底移除 SQLite 轮询 hack |
| 历史轨迹与实时流 | `LanguageServerService/GetCascadeTrajectory`、`GetCascadeTrajectorySteps`、`StreamCascadeReactiveUpdates`、`StreamAgentStateUpdates` | **只读订阅实时状态流，打开任意运行中会话绝不打断桌面端执行**；支持步进增量合并与历史分页 |
| 发送、排队与停止 | `LanguageServerService/StartCascade`、`SendUserCascadeMessage`、`DeleteQueuedUserInputStep`、`CancelCascadeInvocation`、`ForceStopCascadeTree`、`ForkConversation` | 支持运行中排队消息、删除排队项、中断当前轮次、分支会话、图片与文件附件 |
| 审批与人工交互 | `LanguageServerService/HandleCascadeUserInteraction` | 监听 `StreamCascadeReactiveUpdates` 中处于等待确认（`WAITING_FOR_USER`）的步骤，弹出 Quay 原生审批/提问卡片；桌面端已确认后流式推送自动消卡片 |
| 模型/模式/工作区/Skill | `LanguageServerService/GetCascadeModelConfigData`、`ListAvailableModels`、`GetAllSkills`、`GetAllWorkflows`、`ListProjects`、`CreateProject`、`DeleteProject`、`SetProjectArchived`、`UpdatePermissionSettings` | 同步桌面端可用模型、推理档位/模式、项目分组、`/` 工作流与 Skills |
| 文件/产物/终端 | `LanguageServerService/ListAgentArtifacts`、`ListAgentFiles`、`CreateTerminal`、`ListTerminals`、`SendTerminalInput`、`StreamTerminalOutput`、`CloseTerminal` + 公共 SSH 文件浏览兜底 | 完整打通右侧栏「轨迹 / 文件 / 终端 / 产物」 |

> **工程落地校验点（Builder 须在编码 Antigravity RPC 前执行一次）**：`product.v1.ConversationService/*` 的 JSON schema 已由内置规范明确给出；`exa.language_server_pb.LanguageServerService/*` 中 `SendUserCascadeMessage`、`StreamCascadeReactiveUpdates`、`HandleCascadeUserInteraction`、`GetCascadeTrajectorySteps` 的嵌套字段名（camelCase protobuf-JSON）在实施阶段须先对照官方 `language_server` 嵌入式 proto descriptor / 桌面前端 bundle 核实精确字段键并固化到单元测试夹具，禁止盲猜字段名。

---

### 6.4 Quay 全模块对齐方案（对齐 DSH 主连接）

**控制器生命周期与全局桥接（用户已确认）**：
- 将活跃的 `CodexChatController` 与 `AntigravityChatController` 实例托管至全局 **`GatewayViewModel`**（按 `hostId` 持有，不再随 `CodexChatScreen` / `AntigravityChatScreen` 的 Compose `onDispose` 销毁，仅在显式断开、删除主机或切换宿主并释放时清理），从而在 App 退后台或切页时仍能保持连接、接收通知并响应流体云一键操作。
- 新增轻量的 **`RemoteAgentStatusBridge`**，将 Codex / Antigravity 的连接态、运行态、审批/提问待办与完成事件统一接入 `DshKeepAliveService`、`DshNotificationManager`、`IslandSource` / `IslandPublisher`，并将 `IslandActionReceiver` 重构为多态动作分发器（支持 DSH / Codex / Antigravity），避免把两套远程连接塞进臃肿的 `LiveSession`。

实现全部 11 项 Quay 原生模块对齐：

| # | Quay 模块 | 当前状态 | 重构后目标（Codex & Antigravity 均对齐） |
|---|---|---|---|
| 1 | 左侧会话与项目分组 | 仅基础列表，无置顶/搜索/实时等待态 | 按项目/CWD 分组 + 置顶组 + 归档组；实时 `RUNNING / WAITING_APPROVAL / IDLE` 徽标；支持侧栏搜索过滤 |
| 2 | 会话长按菜单 CRUD | 全部空实现 | 完整接线：**置顶/取消置顶、重命名、分支（Fork）、归档/取消归档、删除、复制会话 ID**，双向同步桌面端 |
| 3 | 工作区 / 项目管理 | 仅新建目录，无重命名/归档/删除 | 复用 `HostDirectoryBrowserDialog` + 对应 RPC（Codex `project/list` + 目录 / Antigravity `ListProjects`/`CreateProject`/`SetProjectArchived`/`DeleteProject`） |
| 4 | 运行中队列与插话 | 运行中直接禁用发送 | 允许运行中发送（排队/插话）：Codex 走 `turn/steer` + `thread/queue/changed`；Antigravity 走 `SendUserCascadeMessage` 队列 + `DeleteQueuedUserInputStep`，展示输入框上方排队条并支持删除 |
| 5 | `/` 斜杠指令与 Skill 浮层 | 空列表 | 自动拉取远端 Skills（Codex `skills/list`；Antigravity `GetAllSkills` + `GetAllWorkflows`）+ 常用内置指令（`/compact`、`/fork`、`/clear` 等），接入 `SlashCommands` 浮层 |
| 6 | 模型 / 推理强度 / 权限模式 | Antigravity 缺推理档位；切换同步弱 | 统一接入 `ModelSelectorSheet`（含收藏持久化、推理档位滑块、权限/执行模式即时同步到桌面端） |
| 7 | 流式渲染与历史性能 | 每 delta 直接重建整表；切换会闪 | 引入与 DSH 同款的 **50ms 渲染节流泵**（合并高频 delta）+ 顶部历史分页加载 + 按 `key` 稳定 Diff 避免卡顿与重复回放 |
| 8 | 右侧栏全模块（轨迹/用量 + 文件/终端/产物） | 仅轨迹 Tab，其余为空 | **`[设计默认决策]` 复用 DSH 现有 `ReplicaRightSidebar` 两栏结构（`轨迹` / `性能用量`），在侧栏内通过入口卡片 + 侧滑子页承载 `文件`、`终端`、`产物`**（与 DSH 交互 100% 一致，避免窄屏 5 Tab 拥挤）：远端文件浏览器与预览/下载（Codex `fs/*` + SSH 兜底；Antigravity `ListAgentFiles` + SSH 兜底）、远端交互终端（`BotTerminalPage` 复用 SSH PTY / RPC Terminal）、产物页（Antigravity `ListAgentArtifacts`；Codex 同时支持只读 Diff 检视与通过 `LocalDownloadStore` 导出下载变更文件）、Token 与上下文用量统计（Codex `thread/tokenUsage/updated` + `account/rateLimits/read`） |
| 9 | 通知、保活与流体云（Island 一键交互） | 完全未接入 | **用户已确认支持流体云/实况通知一键操作**：接入 `DshKeepAliveService`（防熄屏杀连）、`DshNotificationManager`（审批/提问/完成/失败/断线分级推送，任一端处理后按 `dedupKey` 自动消通知）、`IslandSource` + 多态 `IslandActionReceiver`（ColorOS 流体云 / Android 16 实况胶囊实时显示运行进度与等待授权，并支持**一键「允许一次 / 拒绝 / 停止」**；安全默认映射：Codex 允许=`accept` / 拒绝=`decline` / 停止=`turn/interrupt`，Antigravity 允许=`allow_once` / 拒绝=`reject_once` / 停止=`CancelCascadeInvocation`；复杂多题提问点击卡片直达会话页处理） |
| 10 | 本地加密缓存秒开 | 无缓存，切主机空白 | 复用 Android Keystore 加密存储缓存各主机最近会话列表与最后活跃会话消息快照，冷启动/切主机 `0ms` 呈现，连上后增量刷新 |
| 11 | 添加/编辑主机与诊断页 | 文案仍偏 CLI，缺桌面模式状态与分腿测试 | 更新为「Codex 桌面/远程（SSH）」「Antigravity 桌面/远程（SSH）」，默认开启桌面数据目录与自动挂载运行中桌面端；设置抽屉展示当前连接模式（挂载桌面 / 常驻守护 / CLI 降级）、远端版本、延迟与 5 腿诊断报告 |

---

## 7. 交付规模与分阶段实施顺序

本工作属于**完整项目级重构**，按「稳底座 → 落 Codex → 落 Antigravity → 全模块收口」四阶段推进，每阶段均可独立编译、跑单元测试与真机回归验证：

1. **阶段 1：共享弹性 SSH 底座与系统联动基础**
   - `ResilientSshManager`、`MarkerStreamFilter`、`SshExecSocketBridge`、`RemoteEnvPrelude`、`RemoteFileOps`、SSH PTY 终端通道、`RemoteAgentStatusBridge`（接入 `DshKeepAliveService` / 通知 / Island）、加密本地快照缓存扩展。
2. **阶段 2：Codex 桌面版原生协议全量重构与模块适配**
   - `ssh-websocket-v0`（`unix://` 共享 daemon + `app-server proxy` WS + 旧版降级）、完整 JSON-RPC 2.0 协议适配、50ms 流式节流、全套 Quay UI 模块（CRUD/排队/Skill/文件/终端/用量/审批/提问）与 5 腿诊断 + 单元测试。
3. **阶段 3：Antigravity 桌面版原生协议全量重构与模块适配**
   - 核实 `language_server` ConnectRPC 精确 protobuf-JSON 字段并建立夹具；实现桌面 Hub 优先发现 + 常驻 LS 引导 + `AntigravityConnectClient`（Unary + 5 字节信封 Streaming）+ ACP 降级通道；对接 `ConversationService` + `LanguageServerService`、全套 Quay UI 模块与 5 腿诊断 + 单元测试。
4. **阶段 4：端到端联调、桌面同步验证与收尾**
   - 对照本机/远端真实 Codex Desktop 与 Antigravity Desktop 验证双向实时同步、熄屏保活、切网重连、桌面端重启自愈、UI 与暗黑主题一致性及全量 Gradle 测试与 APK 构建。

---

## 8. 留给实施者的决策范围（What's Left to the Builder）

以下细节在满足本设计约束的前提下，由实施者按代码库现有风格自主决定：
- Kotlin 类/包内部拆分粒度与内部协程 Dispatcher / Channel 缓冲区大小。
- Antigravity `LanguageServerService` 具体 protobuf-JSON 嵌套字段的提取脚本与反序列化容错（必须基于官方二进制/前端 bundle 实测并附带单元测试夹具）。
- 本地加密缓存的条数上限与淘汰策略（建议对齐现有 [SessionCache.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/gateway/SessionCache.kt) 的配额策略）。
- 添加/编辑弹窗与设置抽屉的具体 Compose 视觉微调（沿用 `ChatReplicaTheme` 与现有圆角/间距规范）。
- 单元测试的具体 mock 实现方式（MockWebServer / 内存 PipedStream / Fake `SshSession`）。
