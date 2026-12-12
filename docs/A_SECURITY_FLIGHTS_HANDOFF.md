<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# A 后端修复与 C 的接入清单

本轮只修改 Core、公共对接类型、A 的演示工具及测试，没有改 C 的 Swing 页面或 B 的设备调度。

## A 已提供的行为

### 1. 车位离位与罚款审理分开

传感器观察到错停车辆离开时，仍然解除该车位的物理占用，保留原车位的分配关系。
事件的 `cleared` 表示现场已清理，不代表免除责任。控制中心核实后，即使 `WRONG_BAY`
已经 cleared，也能通过原有 `resolveIncident(CONFIRM_FINE)` 确认配置中的罚款。
仍需正确的事件版本；重复同一请求返回原结果，同一事件不能重复确认罚款。

### 2. 巡逻员上报

同一个 Core 实例的 `CoreOperationsService` 新增兼容旧实现的默认方法，由 EntryParkingService 实现：

```java
CoreRecord.SecurityReport reportSecurityObservation(SecurityReportRequest request);
List<CoreRecord.SecurityReport> getSecurityReports();
```

`SecurityReportRequest` 字段：`requestId`、`observedAt`（Instant/UTC）、`operator`、
可空 `sessionId`、可空 `spaceId`、`type`、`note`。类型是 GENERAL、WRONG_BAY、ACCESSIBILITY_MISUSE。

- 至少关联一个实际会话或车位；两种违规类型必须同时关联会话和观察到的车位。
- WRONG_BAY 的观察车位必须与分配车位不同；ACCESSIBILITY_MISUSE 必须指向无障碍车位。
  即使司机入场时勾选了无障碍需求，巡逻员仍能报告核实发现的资格问题。
- 拒绝未来时间、会话入场前或实际出场后的观察、未知引用、空白人员/说明。
- 上报与关联的 SECURITY_REPORT 事件在同一事务保存，返回值有 `incidentId`；
  此事件也出现在 `getIncidents()`。一般记录不能罚款；违规记录需通过原有确认罚款接口单独核实。
- 上报不会生成 SPACE_ARRIVED/SPACE_LEFT，不修改车位占用、预留或传感器状态，也不会自动收费。
- 相同 requestId 和内容可以安全重试；同 ID 改内容会被拒绝。上报人、观察时间、接收时间、原始说明保留在审计中。

### 3. 已部署数据库中的航班表更新

```java
FlightScheduleView getFlightSchedule();
FlightScheduleView updateFlightSchedule(FlightScheduleUpdateRequest request);
// 原有 getFlights() 现在返回最新生效的航班表。
```

`FlightScheduleView` 是 `version`、可空 `updatedAt`、`flights`。版本 0 是首次部署的配置。
`FlightScheduleUpdateRequest` 是 `requestId`、`expectedVersion`、完整 `flights` 列表、`operator`、`note`。
FlightView 仍使用原有字段和构造：航班号、航空公司、Hall、scheduledAt、departure。

- 更新是整张表的原子替换；前端编辑一行也要保留其余行一起提交。
- 校验航班号唯一、大厅存在和版本匹配，防止两位操作员覆盖彼此的修改。
- 原航班表和每次修改保留在审计；新入场按新表解析航空公司/航班及分配策略。
- 已入场车辆保留原航班、大厅、车位、时间和金额；修改航班表不会改写历史停车记录。
- 更新后重启或从备份恢复仍使用新表。单纯编辑首次部署 JSON 不会替换现有数据库。
- 重试同一请求返回该次更新的原回执；如期间别人又更新过，应再读取 getFlightSchedule() 展示最新版本。

## C 需要单独完成的界面工作

0. **先补审计页编译兼容**：`AuditTrailPanel.describe()` 对 sealed `CoreRecord` 使用穷尽 switch，
   合并 A 后必须增加 SecurityReport、FlightSchedule 两个分支。可直接应用本目录的
   [UI_REDESIGN_CORE_RECORDS.patch](UI_REDESIGN_CORE_RECORDS.patch)：
   `git apply --check docs/UI_REDESIGN_CORE_RECORDS.patch`，检查通过后 `git apply docs/UI_REDESIGN_CORE_RECORDS.patch`。
   补丁只在隔离副本验证，没有代为修改 ui-redesign 分支；未补这两项不能宣称 A+C 已经可编译。
1. **Alerts & Incidents**：不要再以 `cleared && WRONG_BAY` 隐藏确认罚款操作。
   cleared 应明确显示“现场已清理”；确认罚款后刷新会话余额和账单。默认过滤隐藏的已清理事件，要有可发现的历史查询入口。
2. **巡逻上报表单和记录**：提供人员、观察时间、会话/车位、类型和说明；调用上述接口。
   从报告的 incidentId 打开原有事件处理面板。报告只能显示为“人工上报/待核实”，不要把它画成传感器确认占用。
   GENERAL 不显示罚款按钮；违规报告根据现有 fineConfirmed 和事件版本控制确认操作。
   已有同一违规事件时优先打开已有事件处理，避免操作员重复创建和处罚同一次违规。
3. **航班管理页**：显示完整 UTC 日期时间、大厅和抵离方向；读取版本，修改后提交完整列表。
   INVALID_STATE 时重新加载并提示冲突；不能静默覆盖。可提供明确的“准备演示航班”操作，但不要每次启动自动改日期。
4. 所有 Core/数据库操作继续经 GUI 工作线程执行，结果回到 EDT；提交期间禁用重复按钮。
   如持久化结果未知，应恢复 Core 后以原 requestId 和原内容重试；不要直接生成新 ID 重复提交。
5. 用新 Core 完成“错停→离位→事后确认罚款→付款/出场”“人工上报→处理→重启恢复”和
   “更新过期航班→仅填航空公司入场→重启后仍有效”的界面验收。

## 无需等待 C 即可维护演示库

使用包含本轮 A 修复的新 JAR，配置同一套 MIA_DB_*。先关闭连接该部署的 GUI，避免同时写同一个部署。

```text
java -cp project.jar mia.parking.demo.FlightScheduleDemo show
java -cp project.jar mia.parking.demo.FlightScheduleDemo demo-now
java -cp project.jar mia.parking.demo.FlightScheduleDemo apply timetable-update.json
```

`demo-now` 是显式的演示数据操作：以现有部署的最后观察时间与当前时间中较晚者为基准，
把最早航班放到一小时后，其余航班保留间隔。它不会调整既有停车时间或 GUI 模拟时钟。
`apply` 接受完整 FlightScheduleUpdateRequest JSON，例如：

```json
{
  "requestId": "2bd97c04-b9ef-4adb-8837-6692d4dcb572",
  "expectedVersion": 0,
  "operator": "AIRPORT-OPS",
  "note": "Publish the next demonstration timetable",
  "flights": [
    {"flightNumber": "DEMO-101", "airline": "Demo Air", "hall": {"id": "H1"},
     "scheduledAt": "2026-12-20T08:00:00Z", "departure": true}
  ]
}
```

示例日期需按演示日期填写；expectedVersion 来自 show/getFlightSchedule；新操作生成新的 UUID，
重试保留原 UUID。示例是整表替换，并不是只追加一个航班。

## 数据兼容与范围

存储版本升为 6，继续读取 1–5，第一次成功写操作原子升级。仍使用既有 14 张表，不重建数据库。
新格式包含巡逻报告和航班变更，旧 JAR 不应继续连接升级后的数据库；先保留备份，再统一使用新版本。
本轮没有自动更新用户的既有库或正式 db.sql，也没有改动个人七车位配置。

B 的 60× 调度以及单设备启停联调是独立事项。整包突然终止/恢复与新版 GUI 的视觉验收仍需在 C 接入后执行。

## 本轮验证（2026-12-11）

- A 在 main `57ed134` 基础上执行完整 Maven 测试：382 项，0 失败、0 错误、0 跳过；包含真实 MySQL 的事务回滚、未知提交结果重试、版本升级、备份恢复和历史数据检查。
- 与 ui-redesign `a00eb47` 在隔离工作树三方合并，无文本冲突。未应用兼容补丁时 AuditTrailPanel 的穷尽 switch 编译失败；应用上面的两分支补丁后，59 项 GUI 自动测试通过，0 跳过。
- Maven 打包成功；从新 project.jar 执行 FlightScheduleDemo show，成功读取原有演示库，数据库修订号和存储版本均未变化。
- 没有替 C 完成新表单，也没有声称通过新页面的人工视觉验收。正式最终提交包仍需在 C 接入并验收后重新生成。
