<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# GUI 车辆接续

基于已合入 feature/gui 的 Devices 提交 5575e57（合并提交 bbd776d）。

## 使用

Vehicles & Sessions → Active Vehicles：选中会话，详情下方显示 Continue visit。

- ASSIGNED：模拟到位。
- PARKED：模拟离位，由 Core 计算费用。
- AWAITING_EXIT：在 Sessions & Billing 选出口、输入实际车牌和国家，点击 Read exit plate。支付余额、完成安保裁定后可以模拟出场，设备上报实际通过时间。
- CLOSED：可查看离场记录。已实际入场的 CANCELLED 车辆经安保延期后，可在 Sessions & Billing 读牌并模拟出场。

仍使用应用现有的 TrafficSimulationRuntime、Core、Clock 和场景闸机。按钮提交的是点击时选中会话的 sessionId 和界面显示的状态。自动场景车辆是否可接管由 runtime 校验。

费用通过 Session History & Billing 原流程支付。接续按钮不代扣款、不直接修改会话状态。任务进行中三个按钮全部禁用，允许切换查看其他会话；执行目标不会随选择变化。表格刷新通过 sessionId 保留选中项。

同步异常和 CompletionStage 异常统一处理，解包 CompletionException / ExecutionException，显示 ParkingException 的错误码和消息。完成回 EDT 刷新会话、车位、账单及告警；不调用 get()/join()，也不占用 GuiTasks 工作线程等待 future。Stop/Close 沿用 Devices 的排空及取消约定。

## 初版接续功能的历史验证

24 项专项测试通过，0 failures / errors / skipped：

- ContinueVisitPanelTest：6 项；pending 防重复、点击快照、切换选择、EDT 和命令队列响应、同步异常、四类异步 Core 错误及终态按钮禁用。
- GuiWorkflowTest：6 项；包括新增的真实 Swing + Core + Devices 手动车辆全流程。未支付出场被拒绝，账单页支付后实际出场，只有一次支付记录，历史状态刷新为 CLOSED。
- TrafficSimulationRuntimeTest：12 项，包含接续、故障以及 Stop/Close 场景。

主程序 Maven 编译通过。本机测试采用显式 javac 联合编译主源码和测试源码，再执行 Maven Surefire（此前本机普通 Maven testCompile 存在主类查找问题）。本次没有配置 MIA_TEST_DB_URL，未重复运行 MySQL 重启测试；A/B 已报告的数据库测试结果不计入上述 24 项。
