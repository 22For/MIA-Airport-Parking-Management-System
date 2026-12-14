<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# C：PR #10 / #11 接入补充（2026-12-10）

> 2026-12-11 更新：以下保留 C 当时的接入与验证记录。B 的 `e8a24ae` 已作为 `908d8cd` 整合进 ui-redesign，文中的 CANCELLED 运行时依赖已解决；仓库新增 `GuiCancelledExitRecoveryTest` 验证真实 GUI、设备和 MySQL 恢复。界面按钮现为 `1. Pay balance`、`2. Authorize exit`、`3. Simulate exit`，操作含义不变。当前布局、接口范围及集成说明以 [GUI_REDESIGN.md](GUI_REDESIGN.md) 为准。

基于 `ui-redesign@4cc814c`，包含 `feature/core@8dfacf7` 的只读查询接口。此轮修改 GUI，不更改 Core、Devices、数据库或演示配置。

## 已接入与新增

- 沿用 PR #11 的 `getBayDetails`、`getSessionDetails`、`statisticsForZone` 接入：分配车辆与实际观察车辆分开展示，目的大厅来自会话，费用和有效出场期限使用 Core 详情，区域历史查询在后台执行。
- Sessions & Billing → Visits 新增 **Pass exit via devices**。使用应用现有的 `TrafficSimulationRuntime.continueSession(sessionId, expectedStatus)`；不新建 Core、时钟或设备。
- AWAITING_EXIT 可接续；CANCELLED 仅在历史记录有 `entrancePassedAt` 且无实际出场记录时可接续。操作前再次后台读取 `getSessionDetails`，防止旧表格中的已出场记录被重复发送。
- 等待期间禁用历史页付款、授权、设备出场和账单结算动作。切换选中行不会改变已提交的会话 ID / 状态；不在 EDT 上等待 future。
- 成功及失败均在 EDT 刷新历史/收据、Dashboard 和告警。同步异常、CompletionStage 异常均显示 Core 错误码与消息；不代付款、不伪造出场事件。
- **Request exit** 仍只授权所选闸机；**Pass exit via devices** 使用运行时场景的出口并由设备确认通过。界面说明两者的区别。
- 区域统计查询失败或适配器不支持时，清空上一查询的曲线和表格，行程均值显示 Unavailable，避免旧机场/区域数据留在新范围下。

## B 仍需完成的依赖

当前 `feature/devices@5575e57` / 本分支的 `TrafficRun.continueSession` 仍将所有 CANCELLED 会话拒绝为 `INVALID_STATE: This parking session has ended`。

C 的入口和异步接线已准备好；完整的“已真实入场 → no-show 取消 → 安保延期 → 实际出场”仍需 B 实现运行时 CANCELLED 分支并合入。GUI 保留该拒绝及真实 CANCELLED 状态，不绕开设备层，不将取消会话变成 PARKED，也不直接调用 Core 伪造 EXIT_DETECTED。

## 本轮验证

- `HistoryContinuationTest`：8 项通过。覆盖入口证据、未连接运行时、pending/重复点击/切换选择、EDT 响应、四类 Core 同步及异步错误、已实际出场的陈旧选择、区域查询失败后清空旧数据。
- `GuiWorkflowTest`：6 项通过；正常车辆经过实际 GUI 付款后，通过历史页新增按钮调用真实运行时完成 CLOSED，真实出口记录存在，付款只有一笔。
- `ContinueVisitPanelTest`：6 项通过。
- `UiRedesignTest`：5 项通过，包括 1440×940、1100×760、980×640 导航及渲染、实际/分配车辆、区域历史与时长显示。
- 合计上述 25 项通过；没有运行本轮真实 MySQL 测试，也不将测试中受控 CompletionStage 的完成冒充 B 已支持 CANCELLED 出场。

本机普通 Maven 生命周期在 testCompile 阶段无法找到刚生成的项目主类。因此本轮用 JDK 25 将主代码和测试一起编译，再运行 Maven `surefire:test` 执行上述用例；并非声称普通 `mvn test` 全套通过。主代码 Maven compile 阶段已通过。

正式集成 B 更新后，应补充真实运行时及独立 MySQL 恢复的 CANCELLED 出场端到端验收。#10 / #11 的团队评审和远程合并状态不由本地 GUI 验证代替。
