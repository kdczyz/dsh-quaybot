# 对话工作步骤的显示与收起

设置位置：`设置 → 工作步骤与展示`。三个 `ui-chat` 字段各管一件事：

- `transcriptView`：轨迹展示档位（不展示 / 展示部分 / 全部展示）；
- `collapseTiming`：没有正式文本打断时，完成的工具流程何时收起；
- `foldedReplies`：已收起轮次保留全部 Assistant 回复还是最终回答。

右侧轨迹的 `performanceUsage` 在独立「性能与用量」页修改。

## 显示档位

| 档位 | 当前仍在执行的流程 | 已完成的旧流程 |
| --- | --- | --- |
| 不展示 `hidden` | 只显示一行摘要，点开查看全部 | 只显示一行摘要，点开查看全部 |
| 展示部分 `partial`（默认） | 显示最新 3 条步骤 | 正式文本出现后立即收成一行摘要，点开查看全部 |
| 全部展示 `all` | 完整铺开 | 完整铺开 |

折叠窗口始终取最新尾部；展开时更早步骤补在上方。旧值 `compact` / `standard` / `detailed` /
`verbose` / `normal` / `expanded` 读入时统一归到 `partial`；未知值也按 `partial`。

## 收起状态机

- **正式文本是硬边界**：同一轮里 Assistant 一旦输出非空正式文本，它之前已闭合的过程组立即收成
  一行摘要，不管整轮是否还在运行，也不管收起时机选的是哪一项；当前最新的一段工具调用仍展示实时窗口。
- `collapseTiming=completion`（「回答结束后」）：没有正式文本打断时，闭合的旧流程在本轮结束时收起。
- `collapseTiming=next-input`（「下次有新消息时」）：没有正式文本打断时，最新轮保持实时窗口，等下一次
  用户消息、通知、重试或压缩记录推进轮次后再收起。
- `foldedReplies=final`：只在流程已收起时保留该轮最终回答；`all` 保留全部正式回复。
  `final` 下同一轮的多个过程组并成一行，展开后按时间顺序查看全部步骤。
- 点击已收起的摘要行会临时展开该组；正式文本继续出现或轮次结束时清掉旧的手动展开态，
  让它重新按一行摘要显示。`all` 档点击不折叠。

所有行类型（User、Assistant、ProcessGroup、Retry、Compaction、Notice）共用 `latestFlowTurn`，
避免流程与回复对「最新轮」的判断分裂。

## 性能边界

- 长会话先在原始消息层裁出最新 80 个逻辑行，再构建流程分组；边界过程组整组纳入。
- 运行中超长过程组最多铺尾部 12 步，展开后查看全部。
- 上翻历史和侧栏拖动期间冻结流式快照；恢复跟随时接续最新帧。
- 纯文本 delta 不触发运行命令全历史扫描，也不刷新右侧轨迹的原始事件账本。

## 实现落点

- `WorkStepsSettings.kt`：显示档位、收起时机、回复保留的独立设置组件。
- `DshChatModel.TranscriptViewMode`：档位归一、折叠窗口、摘要判定。
- `DshChatModel.buildFlowEntries`：为过程组标记 `followedByFormalText`，只在 `final` 下合并同轮过程组。
- `RemoteMessageList.kt`：维护过程组手动展开态，并在正式文本出现时清理旧展开态。

## 验证

覆盖三档显示、旧档位归一、正式文本出现时旧流程立即收成一行、实时组保留 3 行窗口、
`completion` / `next-input` 两种兜底收起时机、全部/最终回复、手动展开、长轨迹窗口和长会话预分组。

`./gradlew :app:testDebugUnitTest` 与 `./gradlew :app:assembleDebug` 均需通过。
