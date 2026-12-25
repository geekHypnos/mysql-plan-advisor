# v0.7.1 · 公开订单与报表 SQL 对照 / Public workload audit

[设计](../../../../docs/superpowers/specs/2026-12-25-business-coverage-v071.md) · [计划](../../../../docs/superpowers/plans/2026-12-25-business-coverage-v071.md) · [冻结清单](manifest.json) · [逐项结果](comparison.json) · [预实验](pilot.json) · [三版复核](regression-cases.json)

**仅证据和受限能力改进，未达到新增自动推荐目标。** 未提供连续 7 天的授权业务摘要及同源快照。以下均为公开分析 SQL，不是生产频次、业务节省或泛化结论。没有把历史 QAN、Olist 和合成控制放入分母。无新增自动执行授权，无需变更数据库权限。

## T59 样本和复算

|批次（固定 Git 提交）|原文 / 去重 N / 可回放 E|环境|
|---|---:|---|
|[K 电商销售](https://github.com/kulsumfatima09/sql-ecommerce-sales-analysis/tree/24db887bb4400e1b11c4cd60c2f4ca90793d7c66)|21 / 19 / 19|开发组。按分析文件内的三张表定义、3 份配套 CSV，10 客户、6 商品、20 订单。K12 与 K06、K14 与 K08 只改标签，逐条查但不重复计。|
|[P Pizza Sales](https://github.com/RockingAshish/Pizza-Sales-SQL/tree/b11667e92c7ac90584f4a33a46ac0a7e9ad0b703)|14 / 14 / 14|独立来源。queries 下 13 个文件，04 含两条。与说明一致：21,350 单，48,620 明细，96 商品，32 品种。未找到说明中提到的建表脚本，按下文重建。P08 等已用于修复，不再作为盲测。|
|[S 电商数仓](https://github.com/stalinraj0103/ecommerce-data-engineering/tree/6034674e46c3662b4e72e7d70b4fe2256cadb588)|14 / 14 / 0|只作静态对照。processed 的列名、订单及明细拆分与 schema.sql 不一致，不推定映射和数据血缘。|

保留所有 SELECT，未按优化效果筛样。三组都是公开销售分析，不等于三个独立线上应用，缺库存业务及未见过的保留集。OpenCart 的默认存储引擎与只读快照前提不符，不替换引擎冒充原生结果。未随项目再分发第三方 SQL 和 CSV。

复算：按清单中项目前缀、文件名和 SHA-256 核对原始字节，P 的数据在 datasets，S 的查询在 sql。逐文件按文件名升序，移除整行 # 和 -- 注释，统一 LF，按分号拆分并 trim（仅这批经审查不含分隔符的文件），保留 SELECT。清单每项为文件、从 1 开始的语句序号（包括前置非查询）和 UTF-8 摘要。P 表均 InnoDB，只有首列主键；orders 为 INT/DATE/TIME，orders_details 为 INT/INT/VARCHAR(80)/INT，pizzas 为 VARCHAR(80)/VARCHAR(80)/VARCHAR(10)/DECIMAL(10,2)，pizza_types 为 VARCHAR(80)/VARCHAR(120)/VARCHAR(80)/TEXT。orders 的 date/time 对应 order_date/order_time，order_details.csv 对应 orders_details，品种数据用 Latin-1 解码。K 按原始 DDL。只导入数据，不执行外部安装脚本。

## T60 SOAR 固定版实测

SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b，归档 6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6，本机归档构建 2efbeb651897daae038f73f126c28c5a128c5eb1905b6799b3ea3ecc35891d5d。v0.7.0 在独立检出 fed7c45 重建，旧新 JAR 身份见 comparison.json。性能门槛另使用原始验收包。旧 183 项合同及 8 项差异引用 [v0.6.7](../2026-12-25-soar-fixed-v067/README.md)，不宣称重做全部人工裁决。

- **L1 诊断**：两端 DSN 关闭，用固定版 JSON 规则、指纹和工作负载 --soar-rule-policy 核对；去重后 129 个模板×规则 ID，127 个同号，两个 ERR.000 为 P13、P14 的窗口表达式，上游解析失败；MySQL 8.0.44 均成功，分别 358、12 行。保留方言差异，不能把程序未复现解析失败算成规则同号。新旧项目 49 条静态 findings（含位置）一致。同号不是逐项语义证明，未逐位置人工复核部分为 UNKNOWN。
- **L2 索引**：8.0.44 只读源和另一临时空库，固定版禁用 sampling，min-cardinality=0，禁止把源库作为测试库。比较 workload --mode analyze --soar-index-advice --soar-rule-policy 与固定版 IDX 输出。按模板、实际表和有序列比较；跨块同物理键仅计一次，未据此声称每条 JOIN 边等价。去重 33 条，K 的 32 项从 11 增至 32，P 的 20 项从 11 增至 20；新包 52 个键**全部精确匹配**，额外 K09 customers.customer_name 未计入。出建议模板 K 7→16，P 6→10，无整条流失。默认非固定策略的键单列 native，不把复合键后缀当作首列。S 无数据库证据。标准化对照不包含索引实装结论。
- **L3 受检改写**：针对原文触发的 countstar、having 直接比固定输出，并筛查 or2in、sub2join 的适用结构。P01、P04、P05 既有预览；K09、P08 新增。P04 保留匿名计数输出标签，P05 不输出限定星号计数。P09 的 name 可空，存在 NULL 就会多计；S02/S05/S08/S09/S13/S14 等 DISTINCT 不能换成星号。K09、S13 不能将聚合 HAVING 移入 WHERE。这些上游风险不记有效漏项。其余未运行的独立规则仍依赖既有回归，不能外推为全部 SOAR 等价。
- **L4 自动比较**：逐条执行旧新 workload 自动模式；另用 ScreenShapes 对两个包的 16 个入口分别做无库语法准入筛查，均无适用形态。默认 rows 的拒绝不代表用户只应试 rows。未通过准入时不强行分派实际 compare。K、P 两组 G/V/R 均为 0，R/N、R/E 均为 0%，V/G 和 R/V 不适用；S 的 R/E 不适用。新增与流失均 0，无不同赢家需三方实验，无共同采用计时，历史 H 和触达未知。不同来源不合并算总体成功率。

## T61–T62 取舍

K09 从内连接 HAVING 中绑定非空订单主键，P08 的小时分组保留别名。只读的 countstar 输出完整候选，不能因此获得执行权限。另由独立夹具核对私有候选与手工审定的 SQL 完全相同，再比较返回值多重集；MySQL 8.0.20、8.0.44、8.4.4 均一致（10、15 行）。这是值对照而非程序自动完整类型验证，不能计入 V。旧版不执行这些候选，没有旧版执行时间。

在隔离的 P 表单独预实验：每条先预热一对，再交替八对，取 performance_schema 语句级中位数。手工对照不进入产品。P01 2.123→1.291 ms、7 胜但仅省 0.833 ms；P04 11.101→10.895、3 胜；P05 45.195→43.295、5 胜；P08 5.287→5.670、4 胜。没有一条同时达到 6 胜、10%、1 ms 和检查行不增。未新增 COUNT 自动执行形态。A/B/C 无适用原文，不将其改造为目标写法。元数据请求次数、日期预检耗时及单次工具总开销在这些公开查询中未单独采集，记未知。

历史 Olist 8.0.44 对照：TEXT 两入口拒绝，无日期键 NO_GAIN，有日期键仍推荐，workload 原文 10.737→6.876 ms，检查行 99,441→45,101。此为旧能力回归，不计净增。

## T63 独立索引收益（不计改写，不推算生产）

[两次完整执行记录](index-trials.json)。P 中 4 条新增建议全部纳入；另取已有 P04 控制。每轮独立重建 MySQL 8.0.44 临时库。每条查询单独用基础表与数据相同、建表时预置该条全部建议键的副本对照，均更新统计信息。不执行工具输出的 DDL，不混入 SQL 改写；组合键方案按整组判断，未证明每个单键都有贡献。隔离只读连接，预热各一次，8 对交替，结果值与重复数一致，有序报表按原顺序；记录常规 EXPLAIN 和语句级实际计数，不使用估算替代。耗时为服务端毫秒中位数，下降为正。

|模板|首轮 ms|复测 ms|首轮 / 复测下降|两轮各胜|每轮检查行中位数|
|---|---:|---:|---:|---:|---:|
|P02 总销售额|21.797 → 17.729|23.118 → 17.945|18.66% / 22.38%|8/8|97,240 → 48,716|
|P10 日均数量|17.136 → 25.378|17.350 → 25.485|−48.10% / −46.89%|0/8|358 → 358|
|P11 销售额前三|49.621 → 23.423|49.652 → 23.808|52.80% / 52.05%|8/8|145,863 → 48,751|
|P12 类别销售额占比|69.803 → 38.095|69.508 → 38.464|45.42% / 44.66%|8/8|243,104 → 97,468|
|P04 已有控制|6.580 → 3.243|6.494 → 3.237|50.72% / 50.15%|8/8|48,620 → 48,620|

P10 **不采用**：派生表聚合改成 orders 的 index 和明细 ref 后仍慢，358 是服务器报告的语句计数，不能当作所有底表物理读取量。P02、P11、P12 明细访问使用 pizza_id 的 ref。新增建议的 3/4 只表示这四个重建情景两次通过读门槛，不含写入、空间、建键和并发代价，不是全体模板的自动成功率。产品仍输出索引建议，未自动检测或部署这些方案。

## T63–T64 回归及判定

[回归计数和性能摘要](checks.json)。JDK 25，单测 2,117；Python 业务 84 项和 parity 97 项通过（含两条公开证据复算）。早期沙箱拦截了三个回环服务测试，获准后完整重跑。最终同包首次真库 21 套 45 项中 43 通过，8.0.20 semi9、8.0.44 go738 各一轮服务器时间缺失，结果一致但 INCONCLUSIVE。独立探针 400 次中一次 TIMER_END 早于 TIMER_START（约 2.22 秒，TIMER_WAIT 回绕）。专用来宾临时暂停自动校时后 400 次未重现；不证明唯一根因。未改断言、超时和门槛，AutomaticShapesIT 同包三版完整复测通过，按套件最新结果 45/45。校时已恢复，索引收益实验在恢复后进行；实例已停止。

离线性能与 v0.7.0 发布验收包五轮交替，空闲率前后均达标，AST P95 −3.022%、审核 P95 +0.018%、批处理 +0.029%、峰值 RSS +0.244%；门槛 +15%。63 条控制、22 条模拟测量未出现无关 JDBC 增量。原始计划和私有回放不纳入仓库。

复算说明：清单中的外部来源许可未统一核定，不再分发数据。对照模式按 REFERENCE，先在独立环境核实完整 SQL 哈希、确认所连接数据库和只读权限。K/P 的 digest 次数 1、总耗时 0 仅作传输。诊断 ID 不等于诊断次数；索引键按 table.column 列出。comparison.json 的 old/new 是固定策略，native 是普通策略，oldUnmatched/newUnmatched 核对有序前缀；本次新包还逐键核对了完全相同的列序列。索引试验的 rounds[0/1] 为无键/有键，元素为 [毫秒,检查行]。pilot.json 同一结构的两侧指原 SQL / 手工候选。

**English:** 49 public statements, 47 distinct templates, 33 replayable. The fixed-policy advisor matched 52 physical index keys on this cohort; 3 of 4 new Pizza Sales read experiments improved twice. P10 regressed twice. Two new checked previews, no new automatic rewrite wins and no production forecast.

comparison.json 的 diagnosticLocations 依次为固定版原始 Position 与项目 SQL 区间列表（UTF-16，右端不含）。上游大量返回 0，不机械当作同位置或已精确裁决，locationParity 保留 UNKNOWN。indexSources 列出本地查询块、表实例；indexParity 只针对固定输出物理键，不涵盖索引实际收益。
