# GUI 联调、演示与恢复

成员：Yanli Zhang（Core）、Zhuoyan Zhu（Devices）、Meizhu Pan（GUI）。

## 1. 启动与配置

在 IntelliJ 运行 `mia.parking.gui.ParkingDashboardApp`，使用 JDK 25 或更新版本，Working directory 设为仓库根目录。

Windows 也可运行 `./run-demo.ps1`，需已配置 Maven 和 JDK。脚本由 Maven 生成完整运行依赖，包含 Jackson 时间模块和 MySQL 驱动；可用 `-AirportJson`、`-PricingJson`、`-TrafficJson` 指定三个文件。

默认 Program arguments 留空，读取：

- `files/config/airport-10000.json`：10,000 个车位，A 区 4,000、B/C 区各 3,000，共 39 个组；各区车位类型比例相同。
- `files/config/pricing-operations.json`：运营收费规则。
- `files/config/initial-operations.json` 生成合成的初始运营记录。默认有 120 辆在场车辆、1,000 笔已出场历史、100 个账户、10 份已付月包和 60 个航班。
- `files/config/traffic-operations.json` 在启动模拟后增加 24 次到访，另让最多 8 辆已有车辆陆续离场。只有带初始导入标记的在场车辆可被自动接续。

运行 `./run-demo.ps1 -Load peak` 或在 IntelliJ 填 `--load=peak` 可用内存独立检查 50% 占用。可选值有 normal、busy、peak、congestion。指定负载时即使已设置数据库环境变量也只访问内存。要查看个人数据库请清空参数。

使用 `--load=congestion` 时 B 区从 2,399 辆起步。开始模拟后检查 2,400 辆触发预警、2,700 辆暂停、FLOW-5-1 分流至其他分区、2,699 辆恢复至预警、2,399 辆恢复正常。不同区按各自物理占用数判断。

在普通配置的 Traffic configuration 中导入 `traffic-eligibility.json` 后应用，可核对 15 个身份与车型组合。13 辆应结清出场。机场员工和航司员工的商业车各 1 辆会因员工区不接收该车型而被拒绝。

GUI 的可选参数顺序为：`[airport-json] [pricing-json] [traffic-json]`。这与独立 `TrafficSimulationDemo` 的参数顺序不同。示例：

```text
files/config/airport-10000.json files/config/pricing-operations.json files/config/traffic-scenario.json
```

程序按 JSON 的 `numberOfSpaces` 原样生成车位，不再强制每组 50 个。新版 Dashboard 每页显示最多 8 个车位，Parking Spaces 每页最多 50 个，分页不改变真实数量。自建配置时，交通场景的 Gate、Hall 和故障目标 spaceId 必须存在于对应机场中。改为小型或 1000 车位机场时，要同时提供匹配的交通场景。

Parking zone 是地理区域；Floor 是区域的只读楼层（A=地面、B=1 层、C=地下 1 层）；Bay group 是附近的一组车位，选中后会显示 Core 给出的用途、允许车型及无障碍/充电属性。楼层和名称都是示例配置值。原 96 车位 `airport-geographic.json`、62 车位 `airport-operations.json` 及个人 7 车位配置均保留；要运行小样例，将第一个参数换成对应文件。

显式传入三个文件将使用自定义配置。小场景 `traffic-scenario.json` 主要进入靠近 H1/H2 的 A 区。默认运营场景覆盖六个大厅和三个分区。加载车流只会更换后续行程安排，不会清空已存在的会话。

未设置 `MIA_DB_URL` 时运行内存演示：每次启动读取 JSON，关闭后不保留记录。价格计算始终由 Core 完成。

## 2. 课堂演示顺序

1. **Settings → Airport Information / Pricing Plans**：查看真实车位数、区域、组、大厅、Gate 和收费配置。新的内存演示默认 10,000 个车位（4,000/3,000/3,000），分页不减少后台管理的数量；已有 MySQL 部署显示数据库原来的布局。需要展示配置变化时，在内存模式下修改副本并重新启动。大规模测试范围见 [A/C 验证说明](LARGE_AIRPORT_VALIDATION.md)。
2. **顶部 Start simulation**：启动 B 的后台模拟。速度选择器控制同一只模拟时钟。Active Parking 显示在场会话；完整的 `ASSIGNED → PARKED → AWAITING_EXIT → CLOSED` 过程可在历史页查看。
3. **车辆离位**：车位变为 `FREE`，车辆仍为 `AWAITING_EXIT`；释放车位与实际出场是两个不同动作。
4. **Sessions & Billing → Visits**：默认显示车牌、车位、状态、余额和出场时间；勾选 Show all columns 查看刷卡已付（Card paid）、会员递延费用（Deferred）、套餐和全部时间。Visit details 展示实际移动和费用组成。
5. **付款和出口**：选中已离位且有余额的记录，可按 `1. Pay balance` 模拟刷卡。付清后可按 `2. Authorize exit` 申请开闸；`3. Simulate exit` 使用既有设备运行器确认过闸，只有出口传感器事件才将会话置为 `CLOSED`。付款不等于出场。B 的标准场景会自动执行付款和出场，因此正常演示可直接观察完整流程；如需手动点击，降低速度并增加自建场景的 `toExitSeconds`。
6. **Stop and drain**：停止后续新车入场，让已入场车辆继续运行，状态为 `DRAINING`，任务完成后为 `IDLE`。发生异常而未完成出场的会话仍留在 Core，不会为清空界面而被删除。再次 Start 可以开始新一轮。
7. **Alerts & Incidents**：默认查看未解决告警，All records 可查看历史记录与处理决定。Dashboard → View activity log 的 Live feed 是本次运行的即时消息；Alerts & Incidents 是 Core 留存的告警与异常记录，可见 ACTIVE／RESOLVED、OPEN／CLEARED 和已确认罚款。默认交通场景含故障及修复。设备正常关闭显示 OFFLINE，不应被解释为新故障。
8. **关闭窗口**：后台停止新任务，等待当前 Core 操作与写库完成，释放设备和订阅，再关闭窗口。MySQL 模式可以再次启动查看恢复结果。

**Active Parking → New parking session** 打开入场表单。大厅和套餐来自 Core 配置，可选择车型、充电和无障碍需求，也可填写已有会员号。目的大厅／航班／航空公司至少提供一项；航班与航空公司不是普通访客的必填项。手动分配只创建停车会话，后续到位／离位／通过出口仍需要对应设备事件，不能把分配当成车辆已停车。

## 3. 历史账单与会员结算

- **Visits** 包含活跃、关闭和取消的停车记录；**Selected card receipts** 显示在 Visits 中选定会话的成功及失败付款尝试。按登记日期筛选，日期为 UTC；结束日期包含整天。Search 支持车牌、车位、状态等文本搜索。Visit details 可查看实际入出口、资格快照、费用组成和延长后的出场期限。
- **Balance** 为当前未付余额，**Card paid** 只累计成功刷卡金额，**Deferred** 为会员递延费用。界面不重新计算价格、不把失败付款当作收入。
- **Member invoices**：显示 Core 产生的会员账单、结算状态和尝试次数。未结清账单可按 `Retry invoice settlement` 重试模拟结算；成功后更新为 PAID。
- 会员资料和账单必须实际存在于 Core 中。默认内存启动和新版 db.sql 包含会员；自定义空场或旧库可以使用已有会员管理流程。这里的重试按钮并不购买月包。

## 4. MySQL 首次部署与恢复

在运行配置的 Environment variables 中设置：

```text
MIA_DB_URL=jdbc:mysql://localhost:3306/<your_database>
MIA_DB_USER=<your_mysql_user>
MIA_DB_PASSWORD=<fill_locally>
```

数据库需事先存在。密码仅保留在本机运行配置，不写入仓库、截图或报告。每个 IntelliJ 运行配置需使用自己的环境变量；RecoveryDemo 设置过不代表 GUI 会自动继承。

**仅对新的、尚未部署的专用演示库**，先运行 `mia.parking.demo.RecoveryDemo`，Program arguments：

```text
init files/config/airport-10000.json files/config/pricing-operations.json files/config/members-demo.json
```

之后用相同的数据库环境变量运行 GUI。已有部署直接恢复，不能用 init 覆盖。个人原有七车位演示库保持原样；若要用它启动 GUI，需要提供与它的 Gate／Hall／车位匹配的交通 JSON。

恢复时机场结构、收费方案、停车会话、支付、会员账单及告警来自数据库。此时 GUI 的 airport/pricing 参数不替换已部署配置，只有交通场景文件仍需读取。自动备份写到 `files/backups`，该目录已被 Git 忽略。

为避免加速演示后时钟倒退，重启的模拟时间至少为数据库最后一次真实观察／业务记录的时间，不会跳到未来的到期日。MySQL 验证覆盖：

- 关闭并重新启动后，已出场记录仍为 CLOSED，支付 ID、金额与实际出场时间保留。
- 停在车位时关闭，恢复后同一会话仍为 PARKED、同一车位仍为 OCCUPIED。

**恢复的是 Core 数据，不是尚未执行的模拟任务队列。** 再次 Start 开始新一轮交通。之前仍在停车的车辆需要后续设备观察来完成离位和出场；不会伪造这些事件。恢复当天若已超过截止时间，Core 的后台检查会按已有规则产生告警／超时处理。

## 5. 验证命令与范围

普通测试：

```text
mvn test
```

要运行 MySQL 测试，在测试进程设置 `MIA_TEST_DB_URL`、`MIA_TEST_DB_USER`、`MIA_TEST_DB_PASSWORD`，指向单独的测试数据库。测试使用随机前缀表，结束后仅清理自己创建的表。Swing 窗口测试需要可用图形桌面，纯 headless 环境会跳过；未配置测试数据库则 MySQL 测试会跳过。

本轮回归类：`DashboardApplicationTest`、`GuiWorkflowTest`、`GuiMySqlRecoveryTest`、`CoreMonitorShutdownTest`，并保留 `ParkingDisplayTest`。它们覆盖 JSON 数量、后台超时检查、真实 Swing 按钮、Devices/Core 联调、模拟刷卡、实际出口事件、停止排空、故障修复、空闲时监控失败、会员账单重试、关闭等待写库与真实 MySQL 恢复。

2026-12-05 本机验证：全量 **322 项通过，0 失败、0 错误、0 跳过**，其中 **57 项真实 MySQL 测试**。配置／GUI／关闭专项及已有显示回归共 24 项通过。另检查了历史账单与入场表单的实际 Swing 渲染，并验证启动脚本的 Maven 运行依赖生成成功。

2026-12-10 GUI 改版验证：全量 **357 项通过，0 失败、0 错误、0 跳过**，含 **60 项真实 MySQL 测试**。全部页面在 1440×940、1100×760、980×640 渲染检查，原有流程回归继续通过；补充车位释放后复用、停错车位实际车辆显示、分区历史查询、套餐时长及实时刷新保留筛选菜单的测试。详见 [改版映射和说明](GUI_REDESIGN.md)。

共享 DTO／接口签名未改变。本轮补齐的是已有 Core 能力的 GUI 接入；提交包、可执行 JAR、最终 SQL 导出、报告和视频仍按最终提交流程单独准备。
