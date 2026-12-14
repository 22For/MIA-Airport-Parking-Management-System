<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# A 的课堂演示稿

## 演示顺序

1. 先运行 **DeviceSimulationDemo**：这是原来的 A/B 设备接线和两套价格对比。
   空参数运行，两次同样停车 3 小时 1 分钟，分别 €15 和 €12。仍使用你的 7 车位机场配置。
2. 再运行 **CoreOperationsDemo**：展示这轮 A 补的业务规则。
   空参数运行，使用独立的 62 车位完整业务样例，不会覆盖你的 7 车位文件。
3. 老师要看数据库，再运行已有 **RecoveryDemo**，沿用已填好的本地环境变量。
   已初始化的数据库使用 resume，不能再次 init。新运营配置用另一个空的演示部署初始化。

两个运行窗口都把 Working directory 设为项目根目录。CoreOperationsDemo 的航班和时钟固定在
2026-12-02，是演示数据。时间通过代码立即推进，不需要真的等一小时或一个月。

## 开场

中文：我是 Yanli Zhang，负责 Core。我保留了之前的 A/B 接线和两套收费配置，并补齐了车辆和
车位分类、区域容量控制、入口记录、异常处理、会员结算、历史统计和周期备份。

English: I am Yanli Zhang, responsible for Core. We keep the existing A/B integration and the
two pricing configurations. This update adds allocation categories, zone capacity control,
entrance records, incident handling, member billing, historical statistics and periodic backups.

## 第一段：入口识别和真实通过

中文：ENTRY_DETECTED 只表示摄像头识别到了车辆。Core 分配车位后才允许申请开闸。
ENTRY_PASSED 才证明车辆真实通过入口，所以系统分别保存识别、分配和通过时间。
通过后会关闸，并根据入口到车位的距离计算到位期限；到车位之后才开始停车计费。

English: Detection means that a vehicle was seen. After allocation, Core may authorize the
entrance gate. ENTRY_PASSED records the actual crossing. The gate then closes, and the travel
allowance is based on the distance to the bay. Parking charges begin only at bay arrival.

## 第二段：停车、支付和出场

中文：这个新样例停一小时，应付 €4。模拟支付成功后，Core 批准出口开闸。
实际通过出口的事件到达后，会话才成为 CLOSED。开闸、支付和真实出场是不同的记录。
这里使用 V2 收费规则，所以它与之前 3 小时 1 分钟的 €15/€12 对比不是同一个场景。

English: This scenario parks for one hour and owes four euros under its V2 tariff. After a
successful simulated payment, Core permits the exit gate to open. The visit becomes CLOSED
only when physical exit is observed. Payment, authorization and crossing are separate records.

## 第三段：历史和统计

中文：输出显示大厅一天和一个月的实际入场数量，以及入口到车位、车位到出口的平均时间。
这个例子分别是 50 秒和 60 秒。只有观察到完整起止事件的数据才参与平均，不会猜测缺失时间。

English: Hall traffic uses observed entrance crossings. Travel averages use complete observed
start and end events. Here the averages are 50 seconds to the bay and 60 seconds to the exit.
Missing observations are excluded and the sample counts are shown.

## 第四段：分类分配

中文：普通车辆、商用车辆、机场员工、航空公司员工和长停车辆会进入配置规定的不同车位组。
充电和无障碍需求也会一起考虑。区域实际占用达到 80% 时发出提醒，达到 90% 时停止新分配，并寻找其他符合条件的区域。
车辆在前往车位时已有独占预留，界面会单独显示这些预留。

English: Vehicle category, verified employee category, planned stay, charging and accessibility
are considered together. Zones warn at 80% physical occupancy and stop new allocations at 90%.
Each reservation protects its bay while the vehicle is on its way.

## 第五段：停错车位

中文：车辆停错时，实际占用的车位显示 OCCUPIED，但不会覆盖原车位或其他车辆的预留记录。
无障碍违规需要工作人员核实后确认罚款；演示的 €100 是我们配置的样例价格。
车辆离开后清除异常占用，但已经确认的罚款记录会保留，避免丢账或重复收费。

English: An observed wrong bay is marked occupied without overwriting another reservation.
Security must verify an accessibility violation before confirming a fine. The sample €100 is
a configurable demonstration value. Departure clears physical occupancy while preserving the audit.

## 第六段：会员和月结

中文：订阅会员离位后会模拟自动扣款。员工的费用先形成待月结记录，所以当次应付余额是 0，
并不代表免费。到下一个 UTC 月初生成账单，再模拟自动扣款。失败可以重试，同一请求不会重复扣款。
运输运营商的月包购买和续费，仍是之前已做的另外一项功能。

English: Subscriber parking is settled automatically by a local simulator. Employee charges
are deferred to a monthly bill, so a zero immediate balance does not mean free parking. Due
items are invoiced at the next UTC month boundary. Retries are recorded and request replay does
not collect twice. Transport subscription purchase and renewal remain a separate workflow.

## 数据库与备份说明

中文：配置用于首次安装，平时重启从 MySQL 恢复。新记录都能一起恢复。运行应用时有周期任务
检查超时、生成到期账单和导出备份。备份使用新文件名，失败会保留错误并重试，不覆盖旧备份。
数据库测试在独立测试库中执行，不会清空我的课堂演示数据库。

English: Configuration initializes a deployment once; restarts recover it from MySQL. The
running application owns timers for timeouts, due billing and periodic backup. Backups use
new filenames and retry after an observable failure. Database tests use isolated storage.

## 准确说明当前范围

这轮完成的是 A 的核心接口、规则、存储和验收演示。新入口通过事件由本演示驱动显式提供；
B 接入自己的事件产生方式，C 接入 Swing 的显示和操作。原来的 A/B 演示仍可展示已接通的设备流程。
所有支付都是模拟，不能称为真实银行扣款。完整 A/B/C 界面联调要等同伴接入后一起验证。
