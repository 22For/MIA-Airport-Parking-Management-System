<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# PR #8 三项 GUI 审查修复

基于 7a37aa3，修改范围为 C 的 DashboardFrame 及回归测试，未修改共享 DTO、Core 或 Devices 签名。

1. 容量运营状态使用后台查询的 CoreOperationsService.getZoneCapacity()，不再用固定 80/90 阈值推测。占用百分比仍表示 occupied / 全部车位；禁用与占用是独立维度。多区域总览以“in some zones”说明区域限制，避免把个别区域暂停误称为全机场暂停。
2. 两张车辆表的目的大厅均按 sessionId 关联 getVisitHistory() 返回的本次会话大厅。车位最近大厅继续作为车位属性；查询不到真实目的大厅时显示未知，不用最近大厅替代。历史和容量查询均在 GuiTasks 后台执行，并合并连续快照更新。
3. 设备状态按 deviceId 合并刷新；关闭标记同时在回调入队前及 EDT 执行时检查。正常 OFFLINE 不再计入 FAULT 或生成故障消息。原有后台 traffic.close / GuiTasks.close / applicationRuntime.close 等待流程保留。

## 验证

- 主程序 Maven 编译通过。
- ReviewDisplayRegressionTest：4 项；6 个全预留车位、20/50 自定义阈值、目的 H2 与车位最近 H1 的区分、正常 OFFLINE、1000 车位/2004 设备关闭。
- 连同 ParkingDisplayTest、GuiWorkflowTest、ContinueVisitPanelTest：27 项通过，0 failures / errors / skipped。
- 本机千车位关闭样本耗时 51 ms，确认 shutdownFinished、runtime CLOSED 和全部设备 OFFLINE。该数值是本次测试观测，不是性能保证。
- 测试以显式 javac 联合编译源码后执行 Maven Surefire，沿用本机 testCompile 类路径问题的验证方式；没有把结果描述为完整 mvn test 或 MySQL 重启验收。A 的独立 MySQL 验收不计入本次 27 项。
