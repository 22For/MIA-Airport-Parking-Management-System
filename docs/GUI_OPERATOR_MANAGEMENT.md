<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# 会员与异常处置 GUI

对应 PR #8 的补充要求（2026-12-05）。运行入口仍为 `mia.parking.gui.ParkingDashboardApp`。

## 会员与月包

在 Vehicles & Sessions → Members & Monthly Plans 中操作：

- 新建会员时输入编号、姓名、类别及 ISO UTC 有效期，例如 `2026-12-01T00:00:00Z`。选中已有会员可修改资料、勾选或取消 Enabled，再保存。
- 选择 Core 配置中的月包，确认模拟刷卡购买或续费。金额、币种、资格、月包起止时间由 Core 决定，GUI 不计算月末或到期时间。
- 购买后重新查询会员及购买记录；失败结果不会在界面伪造有效资格。
- 提交期间禁止重复操作。未知执行结果保留原请求编号，再次点击同一按钮重试；明确业务拒绝会显示原因并刷新版本。

## 异常处置

在 Security & Devices → Alerts & Incidents 的持久化告警表中选中 operational incident，再点击 Resolve selected incident / confirm fine。

- 支持 ACKNOWLEDGE、CONFIRM_FINE、CLEAR、EXTEND_EXIT。填写操作员及原因，并确认后提交。
- EXTEND_EXIT 需要 ISO UTC 截止时间，由 Core 校验许可窗口；罚款金额使用 Core 配置，不接受 GUI 自定金额。
- 普通告警及已经记录的 Decision 行只读。非法、重复或过期版本请求显示 Core 拒绝原因。
- 成功后重新加载事件和处理记录；Core 通知更新 Dashboard 会话和历史账单。记录展示操作员、说明、罚款及许可截止时间。
- 所有查询与命令复用后台 GuiTasks 队列，关窗沿用既有等待提交完成的流程。

## 验证与边界

新增 OperatorManagementTest：使用实际 Swing 组件与真实内存 Core，覆盖会员表单、启停、购买/续费、失败不生效、相同请求重放、异常处理、防重复提交与过期版本拒绝。与 MembershipManagementTest、CoreCompletionTest、ParkingDisplayTest 合计 48 项通过，0 失败/错误/跳过。

本机 Maven 主程序编译通过；测试使用显式 javac 联合编译主源码和测试源码后执行 Maven Surefire，以避开本机测试编译阶段找不到主类的问题。未把此结果描述为普通 mvn test 全量通过。尚未执行本次 GUI 的 MySQL 重启验收。

恢复车辆和手动入场车辆的设备任务接续仍等待 B 提供确认后的接口；本次未改动 B/C 共用签名，也没有直接修改车辆为 CLOSED。
