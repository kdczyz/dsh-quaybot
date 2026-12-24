# QuayRemote 网关中转 Codex / Antigravity 流量架构设计（方案 C）

- **日期**：2026-12-23
- **关联仓库**：
  - 公网中转 & 独立宿主机桥接：`/home/ubuntu/Desktop/quayremote`
  - DSH 宿主机本地代理：`/home/ubuntu/Desktop/dsh- bot/modules/remote`
  - Android 客户端：`/home/ubuntu/Desktop/Quay`
- **前置架构**：沿用 [quayremote](file:///home/ubuntu/Desktop/quayremote/README.md) 零知识盲中转 + E2EE v2/v3 端到端加密协议 + [EndpointSelector](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/net/EndpointSelector.kt) **同局域网直连（LAN Direct）+ 多中继熔断容灾（Multi-Relay）**双级实际运行链路（对齐 DSH 当前生产实际传输，保持 `quayremote` 零外部 npm 依赖），以及已完成落地的 DSH 体感对齐引擎（[2026-12-23-remote-dsh-ux-parity-design.md](file:///home/ubuntu/Desktop/Quay/docs/superpowers/specs/2026-12-23-remote-dsh-ux-parity-design.md)）。

---

## 1. 意图与背景（Intent & Why）

在手机端使用 Quay 远程操控电脑上的 **Antigravity Desktop** 与 **Codex Desktop** 时，纯 SSH 链路存在天然物理瓶颈：
1. **Java JSch 二次加解密 + `LocalForwarder` 转发开销**：每个包多走两轮用户态拷贝与加密，并发 channel 受单 SSH 窗口流控牵制；
2. **建连与切网重连重**：Wi-Fi/5G 切换或息屏后 SSH 长 TCP 易半开假死，恢复需重走完整 SSH 握手 + 远端发现脚本（0.5~2.5s）；
3. **无法享用 DSH 已有网络红利**：DSH 通过 `quayremote` 已具备同 Wi-Fi 毫秒级局域网直连（`lanEndpoints`）、多域名熔断容灾以及 `rt / media / bulk` 三泳道防队头阻塞。

### 核心目标（Goals）
- **公网中转（`quayremote` server/worker）零协议改动**：继续维持纯零知识盲中转，仅透传 `/__dsh/health`、`/__dsh/handshake`、`/__dsh/bind`、`/__dsh/e2e`、`/__dsh/ws`，中转服务器全程无法窥探任何 Codex / Antigravity 聊天内容、CSRF Token 或文件。
- **第一版即全平台支持（Linux + macOS + Windows）且保持零外部 npm 依赖**：纯 Node.js（>= 20）内置模块实现，覆盖三端进程发现、路径与 `file:///` URI 规范化、Codex 控制通道与交互终端。
- **双宿主形态共用一套核心桥接（方案 C）**：
  - 编写一份零依赖纯 Node.js ESM 模块 `agent-bridge.mjs`（负责 Antigravity 本地发现与转发、Codex 共享守护进程直连、文件与 PTY 终端）；
  - **形态 1（挂入 `dsh- bot`）**：已装 DSH 的电脑直接把 `/__agent/*` 挂入 `127.0.0.1:44691` 现有本地 E2EE 代理（**默认全部开启**），**零新增进程、同一个 `hostId` 同时承载 DSH + Antigravity + Codex**；
  - **形态 2（`quayremote` 独立宿主机桥接 CLI）**：没装 DSH 的电脑直接运行 `quayremote` 新增的 `node src/agent-host-cli.mjs`，内置兼容 `E2eSession` 的轻量 E2EE 终结器 + 零依赖局域网直连（移植 `lan-direct.mjs` 与 `lanEndpoints` 上报）+ `gateway-agent.mjs`，支持账号密码、GitHub 账号 Cookie 导入、以及自建 Cloudflare Worker 密钥模式。
- **手机端 `Quay` 一套网关传输层全适配**：
  - `AntigravityConnectClient` 与 `CodexClient` 抽出传输接口，新增 `Gateway` 传输实现（直接复用 `EndpointSelector` 的 LAN Direct + Multi-Relay 选路 + `E2eSession` + `E2eHttpInterceptor` + `E2eWebSocket`）；
  - 上层 60fps 吐字泵、多会话热缓存、Top-3 预热、倒置贴底列表、本地先行意图层、流体云一键审批全部 **100% 复用**；
  - 现有 SSH 传输模式完整保留，作为未装网关的纯 Linux 服务器兜底。

### 非目标与反目标（Non-Goals & Anti-Goals）
- **非目标**：
  - 不修改 `quayremote` 公网盲中转的认证/路由核心；
  - 不在本里程碑引入 WebRTC DataChannel HTTP/WS 多路复用（当前 DSH 生产实际使用 LAN Direct + Multi-Relay，且引入 `werift` 会破坏 `quayremote` 零依赖约束）；
  - 网关模式下不支持旧版 CLI-only 的 `agy acp` 降级（远端未装桌面 `language_server` 时直接清晰报错，显式跳过仅支持 SSH 的 `AntigravityAcpClient`）；
  - 不修改 Antigravity / Codex 官方桌面程序；不删除或弱化现有 SSH 通道。
- **反目标**：
  - **绝不**将 Antigravity 的 `csrfToken` 或 Codex 本地控制凭证暴露到公网或手机端明文配置（全部由宿主机本地按需发现并注入）；
  - **绝不**接受客户端经网络 RPC 传入 `codexPath` / `antigravityPath` / `codexEnv` 等可执行路径或环境变量覆盖（防止任意二进制执行 / `LD_PRELOAD` 注入；仅允许宿主机本地配置或宿主机环境变量覆盖）；
  - **绝不**重启或杀掉远端已在运行的共享 Codex 守护进程（严格遵守原有策略）；
  - **绝不**把长连接 `StreamAgentStateUpdates` 跑在会触发 120s/180s 空闲超时的 HTTP `POST /__dsh/e2e` 上（必须走 `/__dsh/ws` 长连接 + 心跳）；
  - **绝不**让大文件下载/附件上传堵死 `rt` 实时聊天泳道（必须显式走 `X-DSH-Lane: bulk` + `bulkRawClient`）；
  - **绝不**在 `dsh- bot` 模式下因 DSH 未启动而导致 `/__agent/*` 无法绑定（见 §3.3 绑定解耦规则）。

---

## 2. 方案选型（Approaches）

| 方案 | 宿主机形态 | 权衡 | 结论 |
|---|---|---|---|
| **方案 A** | 仅挂入 `dsh- bot` 现有代理 | 装了 DSH 最省事，但纯 Codex/Antigravity 电脑必须先装 DSH | 淘汰 |
| **方案 B** | 仅在 `quayremote` 做独立宿主机 CLI | 不依赖 DSH，但已装 DSH 的电脑会多跑一套进程与设备名额 | 淘汰 |
| **方案 C** | **单一零依赖 `agent-bridge.mjs` + 双宿主入口（`dsh- bot` 内嵌 + `quayremote` 独立 CLI）** | 一份桥接核心、一套手机端客户端、公网中转零改动，兼顾“装了 DSH 一条隧道全搞定”与“未装 DSH 独立秒接” | **已选定** |

---

## 3. 总体架构与端到端协议设计

### 3.1 流量拓扑（端到端零知识盲转发）

```text
手机 Quay App
  │  EndpointSelector 双级选路（同 Wi-Fi LAN 局域网直连 → quayremote 多中继熔断容灾）
  │  E2eSession（P-256 ECDH + AES-256-GCM，支持账号免密 Ticket / 连接密码 / PSK）
  ├── POST /__dsh/e2e   ──▶ 密文信封 p="/__agent/..."（小包走 rt 泳道；文件读写标 X-DSH-Lane: bulk）
  └── WSS  /__dsh/ws    ──▶ 密文 init 帧 p="/__agent/..."（恒走 rt 泳道，15s 端到端心跳保活）
          │
          ▼  （公网经 quayremote 盲转发，或同 Wi-Fi 直连宿主机 LAN 端口）
宿主机 E2EE 终结器（dsh- bot 127.0.0.1:44691 或 quayremote agent-host-cli）
  │  解密后按路径前缀分发（默认全部开启）：
  ├── /__agent/capabilities                 ──▶ 探测本机 Antigravity / Codex 状态、OS 与终端模式
  ├── /__agent/antigravity/rpc/<svc>/<m>    ──▶ 本机 http://127.0.0.1:<lsPort>/<svc>/<m>（本地注入 CSRF）
  ├── /__agent/antigravity/stream           ──▶ WSS 桥：本机 Connect 流 StreamAgentStateUpdates → WS TEXT 帧
  ├── /__agent/codex/rpc                    ──▶ WSS 桥：本机 Codex 控制通道（Unix Socket / proxy）↔ WS TEXT 帧
  ├── /__agent/fs/*                         ──▶ 本机文件/目录/附件接口（当前 OS 用户可读任意目录，含 Windows 盘符）
  ├── /__agent/pty                          ──▶ WSS 桥：本机交互终端（Linux/macOS PTY；Windows UTF-8 PowerShell/cmd）
  └── 其余路径（/api/*、/botmode/* 等）     ──▶ 原样转发本机 DSH（仅 dsh- bot 形态存在）
```

> **为什么 `StreamAgentStateUpdates` 走 `/__dsh/ws` 而非 `POST /__dsh/e2e`？**
> 经核实，`quayremote/src/gateway-server.mjs` 与 `workers/gateway-worker.js` 对 HTTP 请求设置了 `STREAM_IDLE_TIMEOUT_MS = 180s / 120s`，长时间无输出的长连接 HTTP 响应会被中转主动切断；而 `/__dsh/ws` 固定走 `rt` 泳道且支持 15s 端到端 `ping/pong` 心跳与 Worker Hibernation，可无限期零断连保持在线，每收到一个 Connect 5 字节信封帧即刻解包成一条 JSON 文本帧加密推给手机。

---

### 3.2 宿主机核心模块：`agent-bridge.mjs`（零外部依赖 Node >= 20 ESM）

源码主位置放在 `/home/ubuntu/Desktop/quayremote/src/agent-bridge.mjs`（并在 `/home/ubuntu/Desktop/dsh- bot/modules/remote/src/agent-bridge.mjs` 保持同源同步或由构建脚本同步，避免跨仓库硬编码相对路径导致打包失效）。

#### 3.2.1 `GET /__agent/capabilities`（经 `/__dsh/e2e`）
返回宿主机当前能力快照（供手机端连接初始化与诊断页使用）：
```json
{
  "ok": true,
  "protocolVersion": 1,
  "platform": "linux",
  "home": "/home/ubuntu",
  "antigravity": {
    "available": true,
    "transportMode": "DESKTOP_HUB",
    "lsVersion": "1.2.3",
    "appDataDir": "antigravity"
  },
  "codex": {
    "available": true,
    "transportMode": "DESKTOP_SHARED_PROXY",
    "daemonReused": true,
    "version": "codex-cli 0.x"
  },
  "dshAvailable": true
}
```

#### 3.2.2 Antigravity 本地桥接（Linux + macOS + Windows 全平台）
- **服务发现（与官方桌面端 + 现有 SSH 逻辑 100% 一致）**：
  1. 扫描 `path.join(os.homedir(), '.gemini', appDataDir, 'daemon')` 下所有 `hub_*.json`（按 mtime 倒序），通过 Node 跨平台 `process.kill(pid, 0)`（Windows 下由 libuv 原生验证 PID 存活）与 `GET http://127.0.0.1:<httpPort>/healthz` 校验 → 命中则 `DESKTOP_HUB`；
  2. 否则校验常驻发现文件 `ls_<sha256('agy-hub-ssh')[:16]>.json` → 命中则 `PERSISTENT_LS`；
  3. 否则跨平台定位本机 `language_server`（Linux `/opt/Antigravity-App-*/resources/bin/language_server`、macOS `/Applications/Antigravity.app/Contents/Resources/bin/language_server`、Windows `%LOCALAPPDATA%\Programs\Antigravity\resources\bin\language_server.exe` / `%ProgramFiles%\Antigravity\resources\bin\language_server.exe`、`~/.antigravity-hub-server/bin/*/language_server(.exe)` 及宿主机环境变量 `QUAY_ANTIGRAVITY_LS_BIN`），用 `spawn(lsBin, remoteLsArgs, { detached: true, stdio: 'ignore', windowsHide: true }).unref()` 拉起常驻进程并等待发现文件就绪；
  4. 若宿主机未安装 `language_server`，直接返回 `503 { error: "language_server_not_found" }`（网关模式不做 SSH ACP 降级）；
  5. 缓存当前有效 `{ pid, httpPort, csrfToken, lsVersion, transportMode }`，遇本地 `ECONNREFUSED` 或 `401/403` 自动失效重试发现一次。
- **Windows / POSIX `workspaceUris` 规范化**：宿主机提供统一的 `pathToFileUri(fsPath)`（Linux/macOS `file:///home/...`，Windows `file:///C:/Users/...`）与反向解析，并在返回目录与会话 CWD 时保持平台原生路径格式。
- **Unary RPC 代理：`POST /__agent/antigravity/rpc/<service>/<method>`（经 `/__dsh/e2e`）**：
  - 支持查询参数 `?appDataDir=antigravity`（默认 `antigravity`，校验正则 `/^[a-zA-Z0-9._-]{1,64}$/`）；
  - 仅允许白名单服务前缀：`exa.language_server_pb.LanguageServerService/` 与 `product.v1.ConversationService/`；
  - 宿主机本地通过持久化 `http.Agent({ keepAlive: true })` 转发至 `http://127.0.0.1:<httpPort>/<service>/<method>`，本地注入 `Connect-Protocol-Version: 1`、`x-codeium-csrf-token`、`x-antigravity-csrf-token`；
  - **安全保证**：`csrfToken` 仅在宿主机本地内存使用，永不回传给手机或中转。
- **实时增量流代理：`WSS /__agent/antigravity/stream?cascadeId=<id>&appDataDir=<dir>`（经 `/__dsh/ws`）**：
  - 宿主机本地向 `http://127.0.0.1:<httpPort>/exa.language_server_pb.LanguageServerService/StreamAgentStateUpdates` 发起 Connect 5 字节信封流请求（携带 `trajectoryVerbosity: "CLIENT_TRAJECTORY_VERBOSITY_PROD_UI"` 与本地 CSRF Token，且带 `Accept-Encoding: identity`）；
  - 若旧版服务端返回 `404` / `unimplemented`，宿主机自动降级订阅 `StreamCascadeReactiveUpdates` 并向下游推送 `{"kind":"reactive_tick","frame":...}`；
  - 宿主机逐帧解析 Connect 5 字节信封（含 gzip 标志位解压），每帧直接向 `/__dsh/ws` 发送一条 TEXT 帧：
    - 正常增量帧：`{"kind":"agent_state","frame":{...}}`
    - 结束/报错帧：`{"kind":"end","error":...}` 并关闭上游流；
  - 手机关闭 WS 时宿主机立即 `req.destroy()` 取消上游流，零句柄泄漏。

#### 3.2.3 Codex 本地桥接（Linux + macOS + Windows 全平台）
- **守护进程发现与复用（严守“绝不自动重启已有守护进程”）**：
  1. **POSIX（Linux / macOS）**：扫描 `~/.codex/app-server-control/` 下所有有效 Unix Socket（优先直接连接 `/rpc` 验证 WebSocket 握手）；存在则直接复用（`daemonReused = true`），**绝不 kill/重启**；
  2. **Windows 与通用代理通道**：
     - 跨平台定位 `codex`（Linux `/usr/lib/chatgpt/resources/codex`、macOS `/Applications/Codex.app/...`、Windows `codex.exe` / `%LOCALAPPDATA%\Programs\ChatGPT\resources\codex.exe` / `%APPDATA%\npm\codex.cmd` 及宿主机环境变量 `QUAY_CODEX_BIN`）；
     - 存在本机控制通道时，POSIX 优先直连 Unix Socket；Windows 下直接通过官方 `codex.exe app-server proxy` 接入运行中的桌面守护进程（由官方 `proxy` 原生处理 Windows 命名管道/控制端点，**绝不重启已有守护进程**），无运行中守护进程时再拉起共享控制守护进程；
     - 若本机 Codex 版本过旧不支持共享控制守护进程，自动回退连接/拉起本机 `127.0.0.1` WebSocket `app-server`（宿主机配置/环境变量生效，不接受客户端网络传入的 `codexPath` / `codexEnv`）。
- **实时双向代理：`WSS /__agent/codex/rpc`（经 `/__dsh/ws`）**：
  - 宿主机通过 `node:net` 直连 Unix Socket（POSIX）或本地 TCP / `codex app-server proxy` 桥接完成 WebSocket Upgrade（`GET /rpc` + `Host: codex-app-server`），将手机端 `/__dsh/ws` 每一条 JSON-RPC TEXT 帧 **0 改写原样透传** 到本机 Codex 守护进程，并将 Codex 推送的所有通知/审批/delta 帧实时加密回传手机；
  - 手机 WS 断开时立即关闭本机代理连接，不影响桌面端与其他连接。

#### 3.2.4 通用文件 / 目录 / 附件 / 交互终端接口（Linux + macOS + Windows）
替代原 SSH SFTP / `exec` / PTY 通道，**默认全部开启，文件权限与当前宿主机 OS 用户可读目录一致**（支持访问本机任意可读目录）：
- `POST /__agent/fs/dirs`（body `{ path }`）：列举目录子文件夹（对齐 `RemoteDirectoryBrowser.listDirectories`；Windows 下 `path` 为 `"/"` 或 `"__drives__"` 时返回本机可用盘符列表 `C:\`、`D:\` 等，空路径默认返回 `os.homedir()`）；
- `POST /__agent/fs/mkdir`（body `{ parentPath, name }`）：创建目录并返回规范化后的新路径；
- `POST /__agent/fs/list`（body `{ path }`）：列举目录文件与子目录（对齐 `RemoteFileListing`）；
- `POST /__agent/fs/read`（body `{ path }`，走 `X-DSH-Lane: bulk`）：流式返回文件原始字节（单文件上限 32MB）；
- `POST /__agent/fs/upload`（body `{ subdir, fileName, dataBase64 }`，走 `X-DSH-Lane: bulk`）：写入 `path.join(os.homedir(), '.quay-agent', 'attachments')` 并返回远端绝对路径；
- `WSS /__agent/pty?cols=96&rows=28&cwd=<dir>`（经 `/__dsh/ws`）：
  - **Linux / macOS**：优先用 Python `pty` 模块或 `script -qefc`（零原生 C++ 编译依赖）起真 PTY 交互登录 Shell，支持 `{"type":"resize","cols":...,"rows":...}`；
  - **Windows**：零原生依赖启动 `powershell.exe -NoLogo -NoExit`（并设置 UTF-8 编码，回退 `cmd.exe`，`windowsHide: true`）交互子进程，双向实时流式转发 stdin/stdout/stderr（并在 `/__agent/capabilities` 中回报 `ptyMode: "pty" | "pipe"`）；
  - 连接关闭时自动清理子进程树（Windows 下使用 `taskkill /PID <pid> /T /F` 兜底防孤儿进程）。
- **安全护栏**：拒绝 `\0` 空字节与非法文件名字符，所有 `/__agent/*` 接口**必须经 E2EE 已绑定会话访问**，公网明文路径一律 `401/403` 拒绝。

---

### 3.3 双宿主集成设计（方案 C 核心）

#### 宿主形态 1：挂载进 `dsh- bot/modules/remote`（已有 DSH 的电脑）
1. 在 `modules/remote/src/proxy.mjs` 中新增可选 `agentBridge` 注入（默认启用）：
   - `forwardToUpstream`（`/__dsh/e2e` 解密后）：若 `envelope.p.startsWith('/__agent/')`，直接交由 `agentBridge.handleHttp(envelope, { writeFrame, finish, res })` 处理，不走 DSH 上游；
   - `bridgeWebSocket`（`/__dsh/ws` 解密 `init` 帧后）：若 `targetPath.startsWith('/__agent/')`，直接交由 `agentBridge.handleWs(targetPath, { sendData, sendControl, shutdown, onClientData })` 处理；
2. **解耦 `bind` 对 DSH 上游的硬依赖**：
   - 当前 `proxy.mjs:574` 在 `authMode === 'account' || 'password'` 绑定时会强制 `await upstream.ensure({ force: true })` 并在 DSH 未就绪时返回 `502 upstream_unavailable`；
   - 改为：若本次绑定请求携带 `scope: "agent"`（或 `agentBridge` 已启用），当 `upstream.ensure` 失败时记录警告但不拒绝 E2EE 会话绑定（访问 DSH `/api/*` 仍返回 `502`，但 `/__agent/*` 照常可用！），确保即使 DSH Web 暂时未启动也不影响 Codex / Antigravity 网关连接。

#### 宿主形态 2：`quayremote` 独立零依赖宿主机桥接 CLI（未装 DSH 的电脑）
在 `/home/ubuntu/Desktop/quayremote/src/` 新增三个零外部依赖文件：
1. `src/agent-e2e-server.mjs`：精简版 E2EE v2 终结器（复用 `dsh-remote` 同款 P-256 ECDH + AES-256-GCM + `Account` 免密 ticket / `--connect-password` 零知识口令 / PSK `#k=` 校验，监听本地回环供 `gateway-agent` 使用），仅暴露 `/__dsh/health`、`/__dsh/handshake`、`/__dsh/bind`、`/__dsh/e2e`、`/__dsh/ws`，内部全部路由至 `agent-bridge.mjs`；
2. `src/agent-lan-direct.mjs`：移植 `dsh- bot/modules/remote/src/lan-direct.mjs` 的零依赖局域网直连监听与 `lanEndpoints` 周期上报逻辑（监听 `0.0.0.0:<随机或指定端口>`，仅暴露加密 `/__dsh/*`，定期向 `quayremote` 上报私网候选 IPv4/ULA IPv6 供手机端 `EndpointSelector` 同 Wi-Fi 直连）；
3. `src/agent-host-cli.mjs`：支持 **3 种入驻/认证模式**，覆盖所有账号与自建中转形态：
   - **标准 `quayremote` 邮箱密码账号**：`node src/agent-host-cli.mjs login --email ... --password ...`（调用 `/api/auth/app-login` 带 `registerDevice: true` 持久化 `gateway-identity.json` 与 `accountTicketSecret`）；
   - **GitHub OAuth 账号（无密码）**：支持 `--cookie <dsh_hub_user>` 或浏览器登录后导出设备凭证 JSON 导入，同样获得 `hostId`、`secret` 与 `accountTicketSecret`；
   - **自建 / Cloudflare Worker 中转（无账号接口）**：支持 `--gateway-url <url> --host-id <id> --secret <sec> [--connect-password <pw> | --psk]`，完全不依赖 `/api/auth/*` 与 `accountTicketSecret`，同时打印 `#k=` 链接或配对信息供手机手动填入；
   - 启动命令 `node src/agent-host-cli.mjs up` 同时拉起本地 `agent-e2e-server`、`agent-lan-direct` 与 `gateway-agent.mjs`（全平台 Linux / macOS / Windows 零外部依赖运行）。

---

### 3.4 手机端 `Quay` 适配设计

#### 3.4.1 数据模型（`GatewayRegistry.kt` — 100% 向后兼容）
在 `GatewayEntry` 为 `ConnectionKind.CODEX` 与 `ConnectionKind.ANTIGRAVITY` 复用已有网关字段，并新增一个显式传输模式字段：
```kotlin
/** 远端桌面传输模式（仅 CODEX / ANTIGRAVITY 生效）："ssh"（默认，兼容存量配置）或 "gateway"（走 QuayRemote 网关/LAN/P2P）。 */
val remoteTransport: String = "ssh"
```
- 存量所有 SSH 配置默认解码为 `remoteTransport = "ssh"`，**零破坏性变更**；
- 当 `remoteTransport == "gateway"` 时，复用 `GatewayEntry` 已有的 `url`、`accountHostId`、`connectPassword`、`e2ePsk`、`allowInsecureTls` 字段（与 `ConnectionKind.GATEWAY` 完全同构！）。

#### 3.4.2 共享网关通道封装：`RemoteGatewaySessionProvider.kt`
抽离复用于 Codex 与 Antigravity 的网关连接建立器（直接复用 DSH 现有 `EndpointSelector`、`QuayRemoteClient`、`E2eSession`、`E2eHttpInterceptor`、`E2eWebSocket`、`HostIdentityPinStore`）：
1. **自动双级选路（LAN Direct + Multi-Relay）**：
   - 若绑定了 `accountHostId`：拉取账号设备清单获取最新 `lanEndpoints` 与 `e2eFingerprint`，通过 `EndpointSelector` 自动优先探测同 Wi-Fi 局域网直连（<20ms RTT），超时/跨网无缝切换 `quayremote` 多中继熔断容灾（自动续期一次性 `Account` 免密 ticket）；
   - 若为手动网关 URL（带连接密码或 `#k=` PSK）：直接对该 URL 建立 `E2eSession`（同享 E2EE v2 端到端加密）。
2. **产出两套传输句柄**：
   - `e2eHttpClient: OkHttpClient`（挂载 `E2eHttpInterceptor`，自动区分 `rt` 与 `X-DSH-Lane: bulk` 泳道，用于 Antigravity Unary RPC 与通用 `/__agent/fs/*`）；
   - `openE2eWebSocket(targetPath, listener)`（经 `/__dsh/ws` 打开加密 WS，用于 Antigravity `StreamAgentStateUpdates`、Codex `/__agent/codex/rpc` 与 `/__agent/pty`）。
3. **快速保活与切网恢复**：
   - 切网 / 回前台时只需 `GET /__dsh/health`（LAN/WS 探活几十毫秒），断连重连无需重走 SSH 握手和发现脚本，耗时从 **1~3 秒降至 ~100~300ms**！

#### 3.4.3 `AntigravityConnectClient` & `CodexClient` 双传输接入
- **`AntigravityConnectClient`**：
  - `connect()` 根据 `entry.remoteTransport == "gateway"` 走 `RemoteGatewaySessionProvider`（调用 `/__agent/capabilities` 确认可用性；若宿主机无桌面 `language_server` 直接抛出清晰错误并**显式禁止触发仅限 SSH 的 `AntigravityAcpClient` 降级**），否则走现有 SSH + `LocalForwarder`；
  - `unaryCall(serviceMethod, body)`：网关模式下直接 POST `e2eBaseUrl/__agent/antigravity/rpc/$path?appDataDir=$appDataDir`（免带 CSRF，由宿主机注入）；
  - `streamAgentStateUpdates(cascadeId, onUpdate)`：网关模式下直接打开 `E2eWebSocket("/__agent/antigravity/stream?cascadeId=$cascadeId&appDataDir=$appDataDir")`，收到 TEXT 帧解出 `frame` 后直接喂给现有 `AntigravityTrajectoryBuffer` + 60fps `RemoteStreamDisplayPump`！
  - `listHostDirectories` / `createHostDirectory` / `listRemoteFiles` / `readRemoteFileBytes` / `uploadAttachment` / `openPtyShell`：网关模式下直接调用 `/__agent/fs/*` 与 `/__agent/pty`。
- **`CodexClient`**：
  - `connect()` 根据 `entry.remoteTransport == "gateway"` 走 `RemoteGatewaySessionProvider` 并打开 `E2eWebSocket("/__agent/codex/rpc")`，然后直接执行标准 JSON-RPC `initialize` → `initialized` 握手（零 SSH、零 8 字节 marker 过滤、零 `SshExecSocketBridge`！）；
  - 其余所有 JSON-RPC 方法（`thread/*`、`turn/*`、`model/list`、`skills/list`、`fs/*` 等）与 `CodexChatController`（60fps 吐字泵、多会话热缓存、倒置贴底、流体云）**100% 零改动复用**；
  - `openPtyShell` 与附件上传走 `/__agent/pty` 与 `/__agent/fs/upload`。

#### 3.4.4 手机端 UI 入口（`AddHostMenu.kt` & 诊断）
- 新增/编辑 **Antigravity** 或 **Codex** 连接时，顶部提供清晰的传输方式分段切换：**「QuayRemote 网关（推荐 · 局域网直连/低延迟）」** vs **「SSH 直连（免部署）」**；
- 选「QuayRemote 网关」时：
  - 若手机已登录 `quayremote` 账号，直接下拉/一键点选已绑定的在线设备（`remote1` / `我的 Mac` 等），自动填好 `accountHostId` 和 URL，**零手动输密码/IP**；
  - 也支持手工填写自建网关 URL + 连接密码 / `#k=` PSK；
  - **自动隐藏 SSH 专属的 `codexPath` / `codexEnv` / `antigravityPath` 字段**（网关模式下仅由宿主机本地配置控制，保障安全）；
- 传输状态徽标展示当前实际命中的路由（如 `网关 · 局域网直连` / `网关 · 中继 E2EE` / `SSH 隧道`），让用户一眼看到是否走了同 Wi-Fi 直连；
- `ConnectionTester.kt` 为网关模式补齐 4 腿诊断：① 选路与 `/__dsh/health` → ② E2EE 握手与身份绑定 → ③ `/__agent/capabilities` 探测桌面服务 → ④ RPC/WS 实测往返耗时（网关模式下同样不触发 SSH ACP 降级）。

---

## 4. 已拍板与默认工程决策（User Decisions & Builder Calls）

### 你的明确拍板
1. **权限与文件范围**：`dsh- bot` 与独立 `agent-host-cli` 均**默认开启**全部 `/__agent/*` 能力（Antigravity/Codex 转发 + 文件浏览 + 交互终端），文件接口可访问当前 OS 用户本机任意可读目录（对齐 SSH 权限，含 Windows 盘符浏览）。
2. **操作系统范围**：第一版即完整支持 **Linux + macOS + Windows** 三端宿主机（保持零外部 npm/C++ 原生依赖）。

### 审查后收敛的默认工程决策（审阅时如需调整随时提出）
1. **公网中转服务器零改动**：所有新增端点收敛在 `/__dsh/e2e` 与 `/__dsh/ws` 加密隧道内部的 `/__agent/*` 命名空间，已部署的 `quaybot.cc.cd` 等所有中转节点无需重新部署即可直接生效。
2. **传输层对齐 DSH 生产实际（LAN Direct + Multi-Relay）**：独立 `agent-host-cli` 移植零依赖 `lan-direct.mjs` 与 `lanEndpoints` 上报实现同 Wi-Fi 直连，跨网走 `quayremote` 多中继熔断容灾；不引入 `werift`/WebRTC DataChannel 多路复用以保住零依赖契约。
3. **Antigravity 实时流走 `/__dsh/ws` + 网关模式禁 SSH ACP 降级**：避免公网中转 HTTP 120s/180s 空闲超时与缓冲；宿主机未装桌面 `language_server` 时直接清晰报错，不触发 SSH 专属的 `AntigravityAcpClient`。
4. **独立 CLI 全认证兼容**：`agent-host-cli.mjs` 同时支持邮箱密码账号登录、GitHub OAuth 账号 Cookie 导入、以及自建 Cloudflare Worker 的 `--gateway-url --host-id --secret` + 连接密码/PSK 模式。
5. **路径与环境变量宿主机独占**：网关模式下宿主机不接受客户端网络传入的 `codexPath` / `codexEnv` / `antigravityPath`（防任意二进制执行与环境变量注入），Android 网关表单自动隐藏这几项，改由宿主机本地配置/环境变量控制。
6. **Windows 终端零原生依赖**：Linux/macOS 用 Python `pty` / `script` 真 PTY，Windows 用 UTF-8 `powershell.exe`（回退 `cmd.exe`）交互管道，确保三端均 `npm install` 零依赖即开即用。

---

## 5. 影响范围与验证计划

### 涉及仓库与文件
1. **`/home/ubuntu/Desktop/quayremote`**：
   - `src/agent-bridge.mjs`（新建：跨平台 Linux/macOS/Windows Antigravity 发现/CSRF 转发/流桥 + Codex 控制通道桥 + 文件/目录/盘符/附件/终端）
   - `src/agent-e2e-server.mjs`（新建：零依赖本地 E2EE v2 终结器，100% 兼容 `E2eSession.kt`，支持 Account Ticket / Password / PSK）
   - `src/agent-lan-direct.mjs`（新建：移植零依赖局域网直连监听与 `lanEndpoints` 周期上报）
   - `src/agent-host-cli.mjs`（新建：全平台独立宿主机 CLI，支持邮箱密码、GitHub Cookie 导入与自建 Worker 三种入驻方式）
   - `test/agent-bridge.test.mjs`（新建：覆盖 E2EE 握手、Antigravity Unary & WS 流桥、Codex WS 桥、跨平台路径与大文件分流）
2. **`/home/ubuntu/Desktop/dsh- bot/modules/remote`**：
   - `src/agent-bridge.mjs`（同步公共桥接核心）
   - `src/proxy.mjs`（解密后 `/__agent/*` 分流 + `bind` 在 DSH 未就绪时放行 agent 会话）
   - `test/agent-bridge-proxy.test.mjs`（新建：验证 DSH 代理无回归 + `/__agent/*` 加密转发）
3. **`/home/ubuntu/Desktop/Quay`**：
   - `app/src/main/java/com/dsh/remote/gateway/GatewayRegistry.kt`（新增 `remoteTransport` 字段，默认 `"ssh"` 向后兼容）
   - `app/src/main/java/com/dsh/remote/gateway/RemoteGatewaySessionProvider.kt`（新建：复用 `EndpointSelector` + `E2eSession` + `E2eHttpInterceptor` + `E2eWebSocket` + `QuayRemoteClient` 票据续期）
   - `app/src/main/java/com/dsh/remote/antigravity/AntigravityConnectClient.kt`（支持 `gateway` / `ssh` 双传输）
   - `app/src/main/java/com/dsh/remote/codex/CodexClient.kt`（支持 `gateway` / `ssh` 双传输）
   - `app/src/main/java/com/dsh/remote/gateway/ConnectionTester.kt`（支持网关模式 4 腿诊断）
   - `app/src/main/java/com/dsh/remote/ui/GatewayViewModel.kt` & `AddHostMenu.kt`（网关/SSH 切换、账号设备一键选填、传输徽标展示）
   - `app/src/test/java/com/dsh/remote/gateway/RemoteGatewayTransportTest.kt`（新建：路由编码、流帧解析、旧配置兼容性测试）
