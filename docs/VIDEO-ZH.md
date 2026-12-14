# MIA 录屏脚本 · 16 分 30 秒

B → A → C，每人 5 分 30 秒，六个 55 秒镜头。按英文约每分钟 100 词彩排，预留操作与观察时间。介绍团队并演示程序，三人均须发言。上传优酷，把可访问的链接写进 project-report.pdf。

首段用无数据库连接的默认内存窗口或 --load=empty。One journey 从 00:55 到约 03:00 连续拍。各对照组分别在新空场预录。选计划后 Apply scenario 再 Start。Compare results 里按 Parking 比费用，Due 表示未付。先拍结果再启动下一轮。

B 区只拍两次短测试，分别新开 warning 和 suspension，自带计划，直接 Start。每次 10× 约 26–28 秒，剪去等待并标明切换。两个入口 --load 和 New airport 任选一个。不要用 302 辆压力测试替代这两段。原题第 4 页 Security 规定每区 80% 预警和 90% 暂停。第 2 页没有禁止员工开商业车，拒绝只代表当前配置和专属位规则的组合。留出 5 秒显示实际位号和状态。恢复录屏只用独立 MySQL 测试库，先备份并仅终止测试 JVM。

## 00:00–00:55  B · Zhuoyan Zhu  ·  团队与一辆车  (89 英文词)

**画面与操作**  B 开场，三人姓名同屏。无数据库环境 java -jar project.jar，进入 Simulation Center → Traffic plan → One journey → Apply scenario。选 1×，本镜结束时点 Start simulation。

大家好，我是Zhuoyan Zhu。我先带大家跟踪一辆车，Yanli Zhang 比较分配与收费，Meizhu Pan 介绍控制中心。空场保留航班、账户和历史。一倍速下可以看清设备和业务判断的顺序。

## 00:55–01:50  B · Zhuoyan Zhu  ·  入口与到位  (90 英文词)

**画面与操作**  从 00:55 起连续录 125 秒。前 4 秒不要切屏，约第 24 秒到位，指向车牌、车位和 PARKED。

入口相机上报车牌和模拟尺寸。访客提供目的地，未出示会员凭证，系统指定车位。行驶途中该位置处于预留状态，另一辆车不能重复获得该位。到位后传感器和相机确认，开始计费。

## 01:50–02:45  B · Zhuoyan Zhu  ·  车位释放与收费  (93 英文词)

**画面与操作**  旅程第 55–110 秒。短暂 Show bay 后返回。第 99 秒前回车道，录到离位和 AWAITING_EXIT。

车位地图与总览读取同一状态。访客停留 75 秒，按机场规则收费。离位事件释放车位并停止计费，但还没有真正出场。开往出口的时间不计入停车费。

## 02:45–03:40  B · Zhuoyan Zhu  ·  实际出场与复核  (91 英文词)

**画面与操作**  前 15 秒保持出口画面。第 125 秒后再切 Compare results → Charges，选中看 Parked (s)，再点 Outcomes。

出口再次读牌，核对并支付后开闸，出口传感器确认通过才关单。停车费 4 欧元，余额 0。选中行能看实际停车时长，回放不会重复扣费。

## 03:40–04:35  B · Zhuoyan Zhu  ·  错停与巡逻发现  (96 英文词)

**画面与操作**  必须拍完上一轮回放再切。Traffic plan… → Wrong bay & patrol · 1 → Apply scenario → 10× → Start simulation。约第 5 秒到 ACCESS-001，暂停。在 Patrol Reports → Reports 指出 SIM-PATROL-01。

这辆车先停在非分配车位。对比实际与分配编号，传感器及摄像头发现不符。本车流也模拟巡逻员观察到车辆。上报包含模拟巡逻员、实际车位、车辆和时间，控制中心可以把两种证据放在同一事件内复核，避免对同一观察重复处罚。

## 04:35–05:30  B · Zhuoyan Zhu  ·  人工复核与异常处理  (93 英文词)

**画面与操作**  点 Open linked incident，展示原记录，暂不处理。切 Patrol inbox，再回 Simulation Center → Resume。等 IDLE，点 Auto closed，展示 security review 阻断原因。

这里可以查看关联事件。收件箱展示发往巡逻员的通知，报告页展示现场上报，人工上报入口也保留。本次先不裁决。车辆移回正确位置后，原事件仍保留，出口因待复核而拒绝自动放行。下面请 Yanli 比较不同车辆的分配和费用。

## 05:30–06:25  A · Yanli Zhang  ·  从一车到多组  (87 英文词)

**画面与操作**  A 露脸。New airport → empty，Traffic plan 选 Routing & refusals，Apply → 60× → Start → Run anyway，剪至结果。

我是 Yanli Zhang。刚才看完单车，现在对照六次请求。大厅、出发航班、到达航班、航空公司四种目的地可用。无效航班和凭证被拒，未入场所以没有停车账单。

## 06:25–07:20  A · Yanli Zhang  ·  空场与机场布局  (93 英文词)

**画面与操作**  打开 Settings → Airport Information。点 Import JSON，选择 airport-10000.json，展示三份文件和 Open in memory 后取消。切到预录的独立小机场窗口。

这里有三个分区、一万个车位。我们从空场开始，方便看清第一次状态变化。会员、航班、已结束的历史会话仍然存在。启动模拟只增加新事件。机场配置定义分区、车位组和到各大厅的距离。换机场时可以同时选配套的价格和车流，在独立内存环境打开。这里是这样载入的小机场，原机场的数据仍然保留。

## 07:20–08:15  A · Yanli Zhang  ·  航班和分配  (93 英文词)

**画面与操作**  回到主窗口，Flight Timetable → Import JSON… → flights-example.json，确认替换草稿。View published 对比，Reload published 放弃草稿。New parking session 指出 Flight 和 Hall。

这里一次导入六个航班。表格先显示草稿，车辆仍使用已发布的时刻表。系统在替换草稿前检查重复航班号和非法大厅。发布需要操作员及原因。本次保留原时刻表。入口可以提供航班号、大厅或航空公司。系统解析目的地，结合距离、时长及车位需求分配车位。

## 08:15–09:10  A · Yanli Zhang  ·  身份凭证和预设规则  (97 英文词)

**画面与操作**  Members & Plans → 选运输运营商 → Purchase history；再到 Pricing Plans。切至 Simulation Center → Traffic plan… → Member pricing · 5 → Apply scenario，确认 60× 再开始。

车牌只能标识车辆。会员号通过证件或条形码提供，入场时校验。这里展示运输运营商及其月包购买记录，再查看当前定价规则。选五种身份的相同时长短停，使用六十倍速同时运行，随后比较费用。

## 09:10–10:05  A · Yanli Zhang  ·  五类收费  (91 英文词)

**画面与操作**  同一轮点 Compare results → Charges，选中各行，突出 Parking、Discount、Monthly、Due。

五辆车基价都是 4 欧元。访客全价，订阅者 3.20，两类员工各 2，运输月包覆盖 4。余额为零可能代表已结清或被覆盖，要看停车合计和减免各列。

## 10:05–11:00  A · Yanli Zhang  ·  跨日与超时  (89 英文词)

**画面与操作**  Traffic plan → Compare stays，选第 3–8、12 行，再切预录的 Deadlines → Outcomes。

独立事件时钟不改变当前机场。H1 多一秒后基价 7 加收 4。满一天机场员工失去折扣，航司仍有，运输月包再多一秒失去覆盖。16 天按两周加两天收费。到位迟会取消分配，出口迟会阻止放行。下面请 Meizhu 介绍控制中心。

## 11:00–11:55  C · Meizhu Pan  ·  控制中心与全场状态  (95 英文词)

**画面与操作**  C 露脸。新开 --load=normal，Dashboard 指出 120/10,000 与三个区；Simulation Center 保留 Daily operations · 24，60× 点 Start simulation。切 All occupied、All pending。

我是 Meizhu Pan。我们换到独立的普通运营环境，已有 120 辆停放车辆。日常车流新增 24 辆，部分原车辆也会离场，所以占用数与到访数不同。可切换已占用和待到位车位，右侧分区总览保持不变。小网格只展示一页，全场总数在上方。

## 11:55–12:50  C · Meizhu Pan  ·  定位、设备故障与日常结果  (95 英文词)

**画面与操作**  用预录片段缩放 Show bay → Parking Spaces。切 Alerts & Incidents → All records 查 NEAR-099。最后剪入 IDLE 的 Auto closed 21/24 结果。

Show bay 帮助定位实际车位。本次同一车位的传感器和摄像头先后故障，车位停用。两个设备自检通过后可恢复。查看告警和最终结果，21 笔自动结束，另有到位超时、错停和出口超时三种异常。

## 12:50–13:45  C · Meizhu Pan  ·  从 15 到 60  (94 英文词)

**画面与操作**  插入 Eligibility → Outcomes 两条拒绝，再切 Space needs 的 52 行 Charges 与 60 行 Outcomes。

五种身份乘三种车型，共 15 种，两类员工驾驶商业车在当前员工专属位策略和布局下无合适车位。再乘普通、充电、无障碍、两者兼需，得到 60 个请求。52 个接纳、8 个拒绝。身份同时影响资格和价格。

## 13:45–14:40  C · Meizhu Pan  ·  区域预警、暂停、分流与恢复  (94 英文词)

**画面与操作**  先分别预录，不要在同一机场直接切换计划。13:45–14:07 展示 New airport → warning，10× Start。B 区从 2,399 到 2,400，剪至 Compare results → Zone changes 的 WARNING 和 NORMAL。14:07–14:40 明示新窗口 New airport → suspension，10× Start。展示 2,699 → 2,700 → 2,699，放大 SUSPENDED，再切 Outcomes 选 FLOW-2-1，指出 C 区位号。两段都保留原始时间。

阈值按区域判断。全场有 2,483 辆，B 区只有 2,399 辆。再停入一辆达到 80%，触发预警，离开后恢复正常。现在切换到另一个接近 90% 的机场。第一辆车使 B 区达到 2,700，系统暂停向 B 区分配。第二辆分到 C 区。第一辆离开后，B 区回到预警状态。

## 14:40–15:35  C · Meizhu Pan  ·  统计读图与历史追踪  (95 英文词)

**画面与操作**  回 Normal 的 Statistics，选 Last 24 h 后切 Last 15 min、Zone B。框出图例、两段平均时间、Hall traffic · daily/monthly。有空白时切回全机场 24 h。

统计页蓝色实线是实际占用，橙色虚线是已分配未到位，分母均为所选区域总车位数。可以改变时间范围和分区。下方分别计算入口至车位、车位至出口的平均耗时，每段都需要两端观察记录。日、月标签可查看各大厅流量。

## 15:35–16:30  C · Meizhu Pan  ·  中断恢复与结束语  (97 英文词)

**画面与操作**  切预录的隔离 MySQL。拍已停车辆、车牌、车位，停止测试 JVM，重开同库，无 --load 参数，核对同一条记录。最后三人姓名、系统总览。

最后看连接 MySQL 的隔离环境。记下这辆车和车位。在停车期间中断程序，重新连接同一数据库，核对原车辆、原车位和入场记录。设备随模拟重新连接。程序也会定期备份。刚才验证的是中断重启恢复，数据库丢失后的恢复是另一套操作。感谢观看。
