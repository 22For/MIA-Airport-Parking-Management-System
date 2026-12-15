<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# 巡逻上报、罚款与航班维护接口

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

## 通过命令行维护演示航班

使用当前版本的 JAR，配置同一套 MIA_DB_*。先关闭连接该部署的 GUI，避免同时写同一个部署。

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

部署格式与版本兼容说明见 [Core 持久化文档](CORE_PERSISTENCE.md)。
