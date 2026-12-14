<!-- Team members: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067) -->

# A/C 安装交付验收 — 2026-12-11

运行环境为 Windows、OpenJDK 27（编译目标 Java 25）、MySQL 8.4.13。最终运行只需 Java 和可选的 MySQL，不依赖 IntelliJ 或 Maven。

## 已准备的交付内容

| 文件 | 内容 |
| --- | --- |
| README.txt | Java/MySQL 要求、导入、连接环境变量、启动、恢复、配置和故障排查 |
| project.jar | Swing 启动入口及 Jackson/MySQL 运行依赖，保留 JDBC 服务注册 |
| sources.zip | 全部生产/测试 Java、包目录、pom.xml、源码说明和打包脚本 |
| files.zip | 最外层为 files，包含配置资源，不包含运行备份或本机密码 |
| db.sql | 独立 10,000 车位部署及真实 API 生成的模拟历史 |

`project-report.pdf` 和优酷视频仍由团队完成，不能把本验收记录当作最终报告。交付包不包含 MySQL root 密码、IDE 私密配置或真实客户资料。

## 正式演示数据

`SubmissionDataDemo init` 只接受空部署，通过既有 Core、模拟入口/车位/出口设备、付款和月包接口准备数据；重复初始化被拒绝，不重置原库。此工具不修改 B 的设备实现。

- A/B/C 共 10,000 个独立车位，四笔 CLOSED 历史：普通车 A、普通车 B、订阅会员 C、运输运营商 C。
- 两笔停车 CARD 支付、四笔真实出口观察、四个管理会员账号、一笔模拟付款成功的滚动月包；会员结算另外留审计。
- 20 条设备事件、一条已解决的停车超时告警、11 条运营审计。种子数据中车位全部空闲，没有伪造占用。
- 时间根据初始化时刻回溯生成，不写入未来的运行事件；会员/月包仍会按真实保存的日期到期。

MySQL 通过 `mysqldump --single-transaction --no-tablespaces --set-gtid-purged=OFF --column-statistics=0 --skip-add-drop-table --skip-comments --skip-dump-date --complete-insert --order-by-primary` 导出（连接凭据单独提供）。不使用 `--databases`，因此不锁定导入目标库名。

SQL 导入两个新空库后，逐表按主键比对全部行内容；14 张表一致，再用独立 JVM 的 `java -cp project.jar mia.parking.demo.SubmissionDataDemo verify` 恢复通过。SQL SHA-256：

`aad1b83569c951c1a996268ddac2bbd53190b48472c2c1c25ce759034e8c73f7`

## 自动验收

- A 的 `b123cd0` 分支独立完整回归：368 项通过，0 失败/错误/跳过。
- A/C 整合分支完整回归：394 项通过，0 失败/错误/跳过。随后启动默认速度调整的验证见下。
- 最终生产类从 `project.jar` 加载的 GUI 验收：36 + 23 = 59 项通过，0 失败/错误/跳过。`GuiTestSupport` 检查 Core、Devices 运行器及 Swing 类的代码来源，防止误用 target/classes。
- 包含导航、手动入场、停车/离位、支付/出口、故障、会员、安全处置、取消会话继续出场、停止排空、MySQL 关闭恢复和历史账单。
- 14 页面在 1440×940、1100×760、980×640 渲染检查；10,000 车位分页遍历、实时入场刷新及 EDT 响应检查通过。
- JAR 的 Main-Class、MySQL 驱动、JDBC 服务文件、JavaTimeModule 存在；不包含 JUnit/测试类。files.zip 保持 files 顶层目录，源码保留三位成员信息。

## 独立安装目录的实际窗口

安装目录只放 JAR 和从 files.zip 解压的 files；以 `javaw -jar project.jar` 打开原生 Swing 窗口，并连接独立验收库。未从 IDE 或源码 classpath 启动。

- 显示 10,000 车位和导入的四笔历史，设备重新连接后显示 20,004 在线。
- 正常到位、错位/纠正、传感器及摄像头故障/恢复、付款和物理出口都有实际运行记录。
- 点击 Stop & drain 后显示 DRAINING，停止新入场，已有车辆继续，最后回到 IDLE。
- 关闭后新 JVM 恢复 10,000 车位、11 会话、8 笔停车付款、9 个出口；原生 GUI 再次显示相同历史。故意迟到的取消会话和出口超时会话仍保留待处理状态；没有把 IDLE 描述成所有车辆均已出场。
- 原生运行未发现未处理异常。窗口关闭完成，没有结束用户先前打开的其他项目窗口。

### 加速边界及 B 的后续事项

60×、10,000 车位、20,004 设备、真实 MySQL 的组合在本机启动时额外触发了正常车辆到位超时。降为 10× 后正常车辆按场景到位和出场，只留下场景设计的异常。GUI 因此默认 10×，保留 1×/60× 选择；慢机器建议 1×。

请 B 单独复查设备启动/周期自检耗时与 `TrafficSimulationRuntime.play()` 的场景起点、`TrafficRun.start()` 的调度时间关系，并验证高倍速下的正常车辆不会因初始化耗时误判。A/C 本轮不修改设备调度。这不是 10,000 辆车同时出入的性能认证。

## 合并与复现

先合并 PR #10 的 Core/配置/打包，再将 PR #11 改为 main 并合入 GUI；没有把旧批准声称为队友对新提交的审查。

构建和复现命令在 README.txt。打包脚本使用 clean package，避免重复对已包含依赖的 JAR 再次合并资源。生成的交付目录和真实 SQL 留在本机交付目录，不把运行备份/密码提交 Git。

本页记录 2026 年 12 月 11 日的历史运行及当时包的摘要。当前交付的操作与验收以随包 README.txt 和本版实际测试为准。
