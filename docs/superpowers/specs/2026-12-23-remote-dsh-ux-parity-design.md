# Antigravity / Codex 远程连接向 DeepSeekharness（DSH）体感看齐设计文档

- **日期**：2026-12-23
- **工作区**：`/home/ubuntu/Desktop/Quay`
- **前置架构**：基于已完成落地的官方桌面版原生 SSH 重构（[2026-12-23-remote-desktop-ssh-redesign-design.md](file:///home/ubuntu/Desktop/Quay/docs/superpowers/specs/2026-12-23-remote-desktop-ssh-redesign-design.md)）与 Antigravity `StreamAgentStateUpdates` 增量流修复。

---

## 1. 背景与目标（Intent & Why）

在完成官方桌面协议（Antigravity `language_server` ConnectRPC + `StreamAgentStateUpdates`、Codex `ssh-websocket-v0`）重构后，远程连接已具备同进程会话同步能力，但在手机端实际操作体感上仍明显落后于 DeepSeekharness（DSH）：
1. **流式输出顿挫**：Antigravity 的 `StreamAgentStateUpdates` 推送整步 `Step` 快照补丁、Codex 的 WS delta 到达不均，缺少 DSH 的 `StreamDisplayQueue` 60fps 匀速吐字渲染泵；
2. **切会话白屏与串行等待**：当前 `RemoteHostSnapshotCache` 仅保存单主机最后 1 个会话的快照；切换历史会话时 Antigravity 会清空并显示 loading，Codex 更是在 `openThread` 中串行等待 `thread/resume` → `thread/read` → `thread/list` 全部返回后才刷新页面；
3. **滚动与布局割裂**：`AntigravityChatScreen` / `CodexChatScreen` 使用 `reverseMessageLayout = false` 正向列表 + `LaunchedEffect(totalItemCount, lastTextLength) { scrollToItem(last) }`，导致长回复滚不到底、用户上滑阅读历史被强制拽回底部、且每帧全量重建 `flowEntries`；
4. **操作跟手度不足**：置顶、重命名、归档、删除、移除排队、审批响应缺少 DSH 同款代次追踪的 `LocalFirstOverlay`，远端旧快照容易回弹覆盖本地刚点击的状态；
5. **SSH 连接复用与预热不足**：`AntigravityConnectClient` 每次 `unaryCall` 未显式强化长寿命 `ConnectionPool` 与预热，且刚连上主机时未预热最近活跃的历史会话。

### 核心目标（Goals）
- **零侵入电脑端**：不安装任何远端守护代理、不开放额外局域网端口、不修改桌面端官方进程，100% 沿用现有官方原生 SSH 通道。
- **DSH 级丝滑吐字**：Antigravity 与 Codex 均接入 DSH 同款 `StreamDisplayQueue` 60fps 自适应匀速吐字泵，状态/工具/审批帧零延迟放行。
- **切会话 0ms 秒开**：升级为按 `(hostId, sessionId)` 索引的多会话内存热缓存 + 加密磁盘缓存，并在建连后静默预热最近 3 个活跃会话。
- **DSH 同款倒置贴底列表**：双端聊天页切换为 `reverseLayout = true`（`reverseMessageLayout = true`），接入原生 `ChatJumpToLatestButton`，上滑翻历史绝不抢滚、长回复天然贴底。
- **零回弹本地先行交互**：接入复用 DSH 的 `LocalFirstOverlay`，覆盖会话列表注解（置顶/重命名/归档/删除）、排队项移除、审批卡片即时消除。
- **零风险隔离 DSH 主链路**：不重构或侵入 DSH 专属的 `RemoteMessageList.kt`、`LiveSession.kt`、`DshMux.kt` 内部状态机。

### 非目标与反目标（Non-Goals & Anti-Goals）
- **非目标**：不引入电脑端局域网代理/中继/WebRTC 桥接；不合并进 DSH 的 `RemoteMessageList`；不改变官方协议握手与守护进程策略（继续严守 Codex 绝不自动重启已有守护进程）。
- **反目标**：
  - 绝不允许因为匀速吐字队列导致流式结束后文本截断或滞留（必须支持结束自动 settle 放空）；
  - 绝不允许切换会话时把上一会话队列里的残余字符吐到新会话；
  - 绝不允许后台预热抢占前台用户正在打开的会话或发消息带宽；
  - 绝不允许流式渲染期间把用户正在阅读历史的列表强行拉回底部。

---

## 2. 方案选型（Approaches）

| 方案 | 做法 | 权衡 | 结论 |
|---|---|---|---|
| **方案 A：DSH 四大体感引擎全对齐 + 零侵入 SSH 管道榨干** | 复用/抽离 `StreamDisplayQueue`、`LocalFirstOverlay`、`ChatJumpToBottom`，新增 `RemoteMultiSessionCache` + 倒置列表 + SSH 连接池复用与 Top-3 预热 | 改动聚焦于远程连接模块与共享渲染/缓存层，不侵入 DSH 主链路，零远端部署即可覆盖 ~90%~95% 体感差距 | **已选定** |
| **方案 B：轻量体感补丁** | 仅做吐字泵 + 倒置列表 + 已点开会话内存缓存，不做 `LocalFirstOverlay`、预热与连接池调优 | 改动最小，但首次点开历史会话、高频按钮交互防回弹与连续操作 RTT 仍明显落后于 DSH | 淘汰 |
| **方案 C：强制合并进 DSH 的 `RemoteMessageList`** | 将 Antigravity/Codex 硬适配进 2000 行的 `RemoteMessageList` | 像素级共享实现，但 `RemoteMessageList` 深度耦合 `DshCards`、`BotAvatar`、压缩/重试卡，改造极易波及 DSH 主链路 | 淘汰 |

---

## 3. 详细架构设计

### 3.1 统一 60fps 匀速吐字引擎：`RemoteStreamDisplayPump`

复用现有零依赖纯 Kotlin 类 [StreamDisplayQueue.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/gateway/StreamDisplayQueue.kt)，封装一个供 Antigravity 与 Codex 共用的纯 Kotlin 调度器 `RemoteStreamDisplayPump`（放在 `com.dsh.remote.gateway` 或 `com.dsh.remote.ssh`）：

- **输入模型（权威全量 vs 显示上限）**：
  - 每个正在流式生成的消息由 `targetMessageId` 标识，保存：
    - `fullText: String`（远端已到达的权威完整文本）；
    - `displayedLength: Int`（当前屏幕上已放行展示的字符数，满足 `0 <= displayedLength <= fullText.length`）。
  - **Antigravity 适配（块状快照 → 尾部增量）**：
    - `StreamAgentStateUpdates` 推送的 `plannerResponse.response`（以及 `notifyUser.notificationContent`）是不断变长的完整字符串；
    - 当 `targetMessageId` 相同且 `newText.startsWith(prevFullText)` 且 `newText.length > prevFullText.length` 时，提取尾部新增片段 `delta = newText.substring(prevFullText.length)` 调用 `displayQueue.enqueue(delta)`；
    - 若文本被服务端非前缀改写（例如 `modifiedResponse` 替换或回退），直接将 `displayedLength = newText.length` 并 `displayQueue.clear()` + `enqueueUrgent()`，避免拼接错位；
    - 若出现新的 `targetMessageId`（例如新 step 开始），先把上一条消息立即 settle 至 `fullText.length`，再为新消息开启队列。
  - **Codex 适配（原生 delta → 匀速吐字）**：
    - 取代当前 `CodexChatController` 的 50ms 整批 `pendingTextDeltas` 刷新：收到 `item/agentMessage/delta` 后立即写入权威 `fullText`，并把 delta 送入 `displayQueue.enqueue(delta)`；
    - `item/reasoning/summaryTextDelta`、`item/commandExecution/outputDelta`、工具状态变化、审批/提问卡片、`turn/completed` 等非正文事件统一调用 `displayQueue.enqueueUrgent()` 零延迟放行。
- **60fps 渲染节拍**：
  - 仅在“队列非空 或 `displayedLength < fullText.length` 或存在 urgent 标记”时运行 `16ms` 循环；空闲时协程挂起/退出，**空闲 CPU 占用为 0**。
  - 每帧调用 `displayQueue.drainFrame()`，将 `displayedLength = (displayedLength + frame.text.length).coerceAtMost(fullText.length)`，触发 UI 仅刷新当前流式消息文本。
- **安全结算（Settle）与防串台规则**：
  - 当远端进入空闲/完成态（Antigravity `fullyIdle == true` / `!running`；Codex `turn/completed`）时，**不瞬间把积压 300 字硬跳出来**，而是让 `StreamDisplayQueue` 的自适应 8× 追赶在 ~150~300ms 内顺滑吐空；若吐空（`displayQueue.isEmpty`）或超过安全兜底上限（`800ms`），自动强制 `displayedLength = fullText.length` 彻底结算，绝不丢最后一字。
  - 切换会话、新建会话、断开重连、清空会话时，必须立刻 `reset()` 清空队列与 `targetMessageId`，杜绝上一会话字符残留到新会话。

### 3.2 多会话内存热缓存 + 分会话加密持久化：`RemoteMultiSessionCache`

升级 [RemoteAgentStatusBridge.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/gateway/RemoteAgentStatusBridge.kt) 中的 `RemoteHostSnapshotCache`，保留现有主机级索引文件兼容平滑升级，同时扩展**按 `(hostId, sessionId)` 的两级会话缓存**：

- **数据结构**：
  - **主机元信息快照（`HostIndexSnapshot`）**：保存 `activeSessionId`、`activeCwd`、`sessions: List<CachedSessionItem>`（最多 200 条），用于冷启动与主机切换 0ms 秒开侧边栏。
  - **分会话消息快照（`SessionTranscriptSnapshot`）**：
    - 包含 `sessionId`、`cwd`、`savedAt`、`hasMoreHistory`、`olderCursor`、`messages: List<CachedMessageItem>`（最近 160 条，单条正文截断 24KB）。
    - **L1 内存热缓存**：按 `hostId` 维护线程安全 LRU（每台主机最多缓存 **32 个会话**），切会话 **0 磁盘 IO、0 反序列化、0ms 秒开**。
    - **L2 磁盘加密缓存**：路径 `filesDir/remote_host_cache/<hostId>/sessions/<sessionId>.enc.json`（沿用现有 Keystore `AES256_GCM_HKDF_4KB` 加密，单主机最多保留最近 **30 个会话文件**，超限按修改时间淘汰）。
- **切会话零白屏流程**：
  - **Antigravity `openSession(sessionId)`**：
    1. 立即切换 `activeSessionId = sessionId`、`activeCwd` 并清空上一会话的 `RemoteStreamDisplayPump` 与审批；
    2. 查 `RemoteMultiSessionCache.loadSession(hostId, sessionId)`：命中则**立即渲染缓存消息且 `loadingSession = false`（零白屏、零遮罩）**；仅未命中时显示轻量 loading；
    3. 并行建立 `StreamAgentStateUpdates` 实时流，仅在流未返回首帧时用 `PROD_UI` `GetCascadeTrajectory` 补底；收到权威数据后无缝平滑替换并回写 L1/L2。
  - **Codex `openThread(threadId)`**：
    1. 立即切换 `activeThreadId = threadId`、`activeCwd`、重置 `RemoteStreamDisplayPump`；
    2. 查 `RemoteMultiSessionCache.loadSession(hostId, threadId)`：命中则 **0ms 秒开**；
    3. **打破原 3 步串行阻塞**：并发发起 `async { resumeThread(...) }` 与只读 `async { loadThreadSnapshot(...) }`（若旧版 `LEGACY_TCP_WS` 要求先 resume 导致首次冷读失败，则在 `resumeThread` 完成后自动补拉一次），**彻底移除 `openThread` 对 `listThreads(true)` 的同步阻塞**（列表状态由 WS 通知或低优先级后台刷新维持）。
- **写盘节流**：
  - 流式运行中至多每 3 秒写一次当前会话磁盘缓存（L1 内存实时更新）；切会话、回合结束、退后台时立即异步落盘。

### 3.3 DSH 同款倒置贴底列表与智能滚动

改造 [AntigravityChatScreen.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/antigravity/AntigravityChatScreen.kt) 与 [CodexChatScreen.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/codex/CodexChatScreen.kt)：

- **统一开启 `reverseMessageLayout = true`**：
  - 传入 `ChatReplicaScreen(..., reverseMessageLayout = true)`，使 `ChatReplicaScreen` 内置的 [ChatJumpToLatestButton](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/chat/ChatJumpToBottom.kt) 自动按倒置模式工作（索引 0 = 最新内容，上滑超过 48dp 自动淡出「回到底部」悬浮箭头，点击柔和回到底部）。
  - 内部 `LazyColumn` 设置 `reverseLayout = true`，内边距与 DSH [RemoteMessageList.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/chat/RemoteMessageList.kt#L872-L880) 完全一致（`top = bottomPadding.coerceAtLeast(96.dp)`、`bottom = chatContentTopPadding(false)` — 因为 `reverseLayout = true` 下 `contentPadding.top` 在视觉顶部、实际对应物理底部输入栏上方？注意核对 `ChatContentLayout.kt` 注释：`LazyColumn(reverseLayout = true)` **不反转** `PaddingValues` 的物理边缘，即 `top` 始终是屏幕顶部、`bottom` 始终是屏幕底部输入栏区域！实施时严格复用 `top = chatContentTopPadding(false)`、`bottom = bottomPadding.coerceAtLeast(96.dp)`）。
- **条目倒序排列（索引 0 = 屏幕最底最新项）**：
  - 倒置 `LazyColumn` 的渲染顺序从 index 0（最底）向上排布：
    1. 待确认的审批卡 / 提问卡（`approvals.asReversed()` / `questions.asReversed()`），固定贴在最新回复正下方、输入栏正上方；
    2. 聊天流主体 `flowEntries.asReversed()`（最新回复在 index 0 附近，向上依次为历史消息）；
    3. Codex 的「加载更早历史记录」按钮放在列表末尾（即视觉最顶部）。
- **彻底删除全量抢滚 `LaunchedEffect(totalItemCount, lastTextLength)`，完整复用 DSH 贴底守卫（对齐 [RemoteMessageList.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/chat/RemoteMessageList.kt#L667-L707)）**：
  - 复用 DSH 已验证的 `isInvertedListAtLatest`、`latestRowKeyChanged`、`shouldSnapToLatest`、`scrollToLatest`、`programmaticSnapUntilNs`（200ms 保护窗）与 `LocalSidebarMoving` 守卫：
    1. **同条流式吐字**（index 0 条目 key 不变）→ 不触发任何 `scrollToItem`，倒置布局从底边向上自然生长，长回复永不滚错位；
    2. **新 key 条目到达 index 0**（AI 新起回复/工具组、审批卡弹出、桌面端新消息同步进来）→ Compose 的 scroll anchoring 默认会锁住旧 index-0 锚点把新项顶出视口，因此仅在 `autoFollow == true && !sidebarMoving` 时执行一次瞬时 `scrollToLatest(listState, animate = false)` 贴底；
    3. **用户本人主动发送消息**（`ownSendEpoch` 递增）→ 无条件贴底到 index 0；
    4. **用户主动上滑翻看历史**（`autoFollow == false`）→ 绝不被新消息或流式输出拽回底部，由 `ChatJumpToLatestButton` 浮出「回到底部」箭头。
- **渲染性能优化**：
  - 将 `flowEntries` 与 `reversedFlowEntries` 的构造依赖精准收敛，且通过 `RemoteStreamDisplayPump` 的 16ms 帧驱动只刷新发生变化的流式尾部（避免无变化时触发不必要重组）。

### 3.4 本地先行意图层（复用 [LocalFirst.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/gateway/LocalFirst.kt)）

在 `AntigravityChatController` 与 `CodexChatController` 中直接复用 DSH 的 `LocalFirstOverlay<K, V>`（保持单文件零重复实现）：

- **覆盖的 6 类高频交互**：
  1. **置顶（`pinnedOverlay: LocalFirstOverlay<String, Boolean>`）**：点击 0ms 生效，远端列表刷新合并 overlay，RPC 完成后按 `seq` 精确释放，失败仅回滚该代次；
  2. **重命名（`titleOverlay: LocalFirstOverlay<String, String>`）**：保存瞬间更新侧边栏与顶栏标题，不被旧列表快照覆写；
  3. **归档（`archivedOverlay: LocalFirstOverlay<String, Boolean>`）**：瞬间移入/移出归档分组；
  4. **删除会话（`deletedOverlay: LocalFirstOverlay<String, Boolean>`）**：包装两控制器已有的 `deleteSession` / `deleteThread` 方法，点击瞬间从列表消失（若为当前会话同步切空态），防止删除中远端刷新把它画回来；**不改动 DSH 共享的 `LeftSidebar.kt` / `ChatReplicaContracts.kt`**，严守 DSH 主链路隔离；
  5. **移除排队消息（`removedQueueOverlay: LocalFirstOverlay<String, Boolean>`，仅 Antigravity）**：点击「取消排队」瞬间从 QueueDock 消失，不等 SSH RTT（Codex 官方仅提供 `turn/steer` 插话，无队列删除 RPC，不伪造能力）；
  6. **审批/提问卡片（`dismissedApprovalOverlay: LocalFirstOverlay<String, Boolean>`）**：点击「允许/拒绝/提交」瞬间隐藏卡片并推送流体云更新，失败时仅回滚该张卡片并弹出错误提示。
- **纯函数合并器**：提供可单测的 `mergeRemoteSessionsWithOverlay(...)`，确保任何远端 `listSessions()` / `listThreads()` 回调都必须经过 overlay 过滤后再写入 `state`。

### 3.5 零侵入 SSH 管道与预热优化

在绝对不向电脑端安装任何额外服务的前提下，压榨客户端 SSH + HTTP 性能：

1. **Antigravity HTTP Keep-Alive 连接池复用**（[AntigravityConnectClient.kt](file:///home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/antigravity/AntigravityConnectClient.kt)）：
   - 显式配置长寿命 `ConnectionPool(maxIdleConnections = 8, keepAliveDuration = 5, TimeUnit.MINUTES)`；
   - `unaryCall` 与 `checkHealth` 直接复用基础 `httpClient`（借助 OkHttp `newBuilder()` 共享同一 `ConnectionPool` 与 `Dispatcher`，不再反复新建无复用连接，且设置 `retryOnConnectionFailure(true)` 自动处理远端 idle 关闭）；
   - 建连后默认保持 1 条热 HTTP/1.1 Keep-Alive 通道在 `LocalForwarder` 上，后续 `StartCascade` / `SendUserCascadeMessage` / `HandleCascadeUserInteraction` 省去新建 JSch `direct-tcpip` channel 的一次完整 SSH 握手 RTT。
2. **后台 Top-3 活跃会话静默预热**（Antigravity & Codex 共同支持）：
   - 建连拿到会话列表且初始活跃会话加载完毕后（延迟 `800ms` 避开首屏峰值），在低优先级 IO 协程中串行预热**最近更新的前 3 个非活跃会话**（每条限流间隔 `300ms`，仅当 L1 内存缓存尚未命中、且当前无用户输入/流式任务在跑时执行）：
     - Antigravity：拉取精简 `PROD_UI` `GetCascadeTrajectory` 写入 `RemoteMultiSessionCache`（不订阅流，零长连接占用）；
     - Codex：仅调用只读 `loadThreadSnapshot(id, limit = 30)` 写入 `RemoteMultiSessionCache`（绝不调用 `resumeThread`，不干扰桌面端；若旧版 `LEGACY_TCP_WS` 不支持冷读则静默跳过，绝不报错）。
   - 一旦用户主动切会话、发消息或断线，预热协程立即取消让路。
3. **关键链路耗时观测（轻量内建诊断，无侵入）**：
   - 在控制器内记录最近一次「切会话呈现耗时（缓存命中 0ms vs 远端补齐 ms）」「首字到达耗时」摘要，展示在连接设置面板的紧凑诊断行中，便于用户直观对比优化效果。

---

## 4. 关键默认决策（Builder & Design Calls）

以下细节无需反复打断确认，已按 DSH 既有惯例选定合理默认值（如你有不同偏好请直接指出）：
1. **预热数量与策略**：默认静默预热最近 **3 个**非活跃会话，串行低优先级且遇用户操作立即让路，不增加额外常驻流连接。
2. **多会话缓存容量**：L1 内存每主机最多 **32 个会话**，L2 加密磁盘每主机最多 **30 个会话**（每会话最多保留最近 160 条消息）。
3. **吐字队列结束结算兜底**：流结束时让 `StreamDisplayQueue` 以自适应 8× 速平滑吐空，最长不超过 **800ms** 自动强制 settle，兼顾顺滑观感与绝不拖尾。
4. **耗时诊断展示位置**：放在左侧边栏「连接设置」详情内，不占用聊天主界面空间。
5. **共享组件隔离边界**：`deletedOverlay` 仅包裹控制器已有删除逻辑，不改动 DSH 共享 `LeftSidebar.kt` / `ChatReplicaContracts.kt`；`removedQueueOverlay` 仅接入支持队列删除 RPC 的 Antigravity。
6. **倒置列表新项贴底**：严格复用 DSH `RemoteMessageList.kt` 的 `shouldSnapToLatest` + `autoFollow` + 200ms 保护窗策略，解决 Compose 倒置列表插入新 key 时新项落在视口下方的问题。

---

## 5. 影响范围与测试计划

### 涉及文件
- **共享引擎层**：
  - `app/src/main/java/com/dsh/remote/gateway/RemoteStreamDisplayPump.kt`（新建：封装 `StreamDisplayQueue` 60fps 渲染泵与块状快照 diff 适配）
  - `app/src/main/java/com/dsh/remote/gateway/RemoteAgentStatusBridge.kt`（扩展 `RemoteHostSnapshotCache` 为多会话 L1 LRU + L2 加密磁盘缓存，向后兼容旧主机快照）
- **Antigravity**：
  - `app/src/main/java/com/dsh/remote/antigravity/AntigravityConnectClient.kt`（长寿命 `ConnectionPool` + keep-alive 复用）
  - `app/src/main/java/com/dsh/remote/antigravity/AntigravityChatController.kt`（接入 `RemoteStreamDisplayPump`、多会话缓存秒开、Top-3 静默预热、`LocalFirstOverlay`、耗时统计）
  - `app/src/main/java/com/dsh/remote/ui/screens/antigravity/AntigravityChatScreen.kt`（切换 `reverseMessageLayout = true` 倒置贴底列表、去抢滚、展示耗时诊断）
- **Codex**：
  - `app/src/main/java/com/dsh/remote/codex/CodexChatController.kt`（接入 `RemoteStreamDisplayPump` 替换 50ms 批刷、多会话缓存秒开、解除 `openThread` 串行阻塞、Top-3 静默预热、`LocalFirstOverlay`、耗时统计）
  - `app/src/main/java/com/dsh/remote/ui/screens/codex/CodexChatScreen.kt`（切换 `reverseMessageLayout = true` 倒置贴底列表、去抢滚、展示耗时诊断）

### 单元测试覆盖
- `RemoteStreamDisplayPumpTest`：测试前缀增量入队、非前缀改写回退、urgent 帧插队、结束 800ms settle 兜底、切会话 reset 防串台；
- `RemoteMultiSessionCacheTest`：测试 L1 内存命中、L2 磁盘淘汰上限、向后兼容旧版单会话快照；
- `RemoteLocalFirstOverlayTest`：测试置顶/重命名/归档/删除/排队移除/审批消除的代次防回弹与并发连点语义；
- 全量回归：`./gradlew testDebugUnitTest assembleDebug` 零失败。
