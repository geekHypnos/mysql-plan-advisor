# 固定版 SOAR 验收：DDL 位置、规则回调及双版本回归

固定 SOAR `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`，受测 JAR SHA-256 `2c67a0f468a53f1a81dd57fb536558cc269854cab07cb0bb15a78dd105889cd2`。本文报告同一构建，旧构建只用于位置差异比较。未分发 JAR。

**结论：本次回归通过，可按以下范围发布。** 不是所有 SQL、所有物理索引或所有改写均与固定版等价。见[逐项证据](evidence-index.json)、[逐项原标准与正反例](ledger/release-rows.json)及[离线回放](ledger/acceptance-balance.json)。按 category + key 关联；序号从零开始。诊断注册码、改写名、索引行为和分派不是同一种单位，不计算综合等价率。

|工作项|核对结果|
|---|---|
|T0 固定参照|[21 份离线产物](offline-repeat.json)分别运行两遍，散列一致。上游源码、二进制、JAR 和输入分别校验。|
|T1 诊断|125 个编号，116 组常规/配置正反例、7 组特殊入口、2 项上游未启用。另验 [1,037 条输入](regression.json)的可见编号和级别集合。|
|T2 改写|[23 个注册名](ledger/balance-controls/rewrite-lifecycle.json)逐名关闭、开启、反例、再执行。20 个有行为，innull、or2union、join2sub 三个原样返回。见[实际效果](rewrite-index.json)。|
|T3 索引|I01–21 均有入口，区分无库提示、可执行性待核对的物理建议和仅供比较的固定版展示，见下文。|
|T4 分派|[P01–19](dispatch-index.json)，离线回放与双版本实测分别列出。包括错误、配置、冲突、组合顺序、直接函数、可选 profiling 和 trace。|
|T5 同构建回归|1,914 项 Java 单测、116 项 Python 测试通过；[15 套 30 项集成测试](integration.json)无失败、无跳过。两版另做 YEAR 与隔离 DDL 实测。|

## DDL 位置修复

[对比上一构建](ddl-locations.json)：349 条公开输入的 953 条本地诊断中，140 条输入、411 条诊断只改变第一处 SQL span。按单条输入内去掉首个副本后的完全相同公开记录数计，79 → 0。未删除诊断；同一编号可能对应不同列。对比脚本按原顺序检查严重度、建议、后续证据等不变，位置是 UTF-16 左闭右开区间。

列级告警定位实际列名，CHANGE 定位新列；索引和外键按各自定义定位。列名或序号无法与解析结果对应时保留表级位置，不猜测。测试包含嵌套小数参数、注释、引号内逗号、非 BMP 字符、组合 ADD、DROP、同名表列和两条外键。独立的固定版文本锚点不是第二个物理列。[21 个坐标可比的上游非零起点](diagnostic-location-offsets.csv)均有匹配位置。

## 诊断参照和语句类型

- [直接调用固定源码 Go 函数](callbacks.json)与[隔离两套 CLI](isolated.json)分别核对。116 组、232 次阳性/阴性调用，阳性级别一致，12 个非零位置有匹配起点。KEY.010、RES.008、ALI.002、TBL.003、TBL.007 的触发输入有解析错误但回调仍返回结果，不据此宣称可执行。另对 4 条内外连接分别调用 JOI.003、JOI.004，8 次均返回 OK；两套 CLI 都保留独立 COL.001。两遍直接回放完全一致。Go 文件仅为测试参照，不是 Java 工具的运行依赖。
- ALT.002、ARG.003、CLA.016、COL.007、GRP.001、LIT.004、TBL.008 走有序、元数据或专用回调，见逐项记录，不将它们伪装成普通静态命中。
- [103 个语句观测](soar-workload-current.csv)归并为 [82 类](types.csv)。77 类有定位诊断，另 5 类（事务开始、提交、回滚、KILL 和 UNLOCK TABLES）只对照了[13 条指纹长度策略控制](soar-terminal-controls.csv)，不代表理解所有子句，也不授予执行这些语句的权限。CSV 的 baseline 是历史状态，current 才是本次结果。

## 改写、索引和实测

[90 个改写输入](rewrite-inputs.json)逐项拆分：4 全文一致、41 词法一致、19 上游未实质改变、10 条需字典或显式预览、4 条固定版会改变结果、2 条原 SQL 无效、8 条无上游输出、2 条上游命令错误。后三种不能算等价通过。另核对 [34 条格式化及终止符](surface.json)，列标签检查见两版 select-effects。写入、DDL 的效果仅在测试夹具中验证，生产入口不执行这些候选。

[8.0.20](8.0.20-catalog-boundaries.json)和[8.0.44](8.0.44-catalog-boundaries.json)各 64 项：固定版展示 62 一致、2 上游报错；物理建议 38 一致、24 不同、2 不可比。另设的关闭 EXPLAIN 控制不代替原失败。最初 25 条索引差异实建后，14 条 Java 检查行数更少、11 条持平。另 12 条别名连接展示均一致，物理建议 2 同 10 异；未对这 12 条声称收益。对照展示不代替按实际表和访问方向选择的索引。

300,004 行合成数据，YEAR 等值改半开区间，ALL → range（ix_trip_day）。两侧均为 74 个结果组，结果相同。下表为预热 1 对后交错 8 对的语句级 ROWS_EXAMINED 与服务器耗时中位数，不是计划估算。权限不足的对照见 [8.0.20](8.0.20-counters.json) 与 [8.0.44](8.0.44-counters.json)。

|MySQL|检查行数 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|42.628 → 4.320|
|[8.0.44](8.0.44.json)|300,004 → 5,477|29.746 → 3.013|

## 核对方法

从 benchmarks/business-sql/parity 运行，SOAR_ARCHIVE 为固定源码包，MPA_SOAR_ORACLE 为对应二进制。直接参照需要 Go 和可执行 amd64 的环境；从已验证 SHA-256 的源码归档离线编译，使用其中 vendor。

    d=../acceptance/2026-12-12-ddl-locations
    j=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
    python3 check.py "$SOAR_ARCHIVE"
    python3 check_direct_pairs.py "$SOAR_ARCHIVE" "$d/isolated.json" "$MPA_SOAR_ORACLE" "$j" "$JAVA_HOME/bin/java" | diff - "$d/callbacks.json"
    python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$d" "$j" | diff - "$d/rewrite-index.json"
    python3 audit_build.py "$d" "$j" | diff - "$d/evidence-index.json"
    python3 -m unittest discover -q

逐条位置差异另需前后两版用 oracle.py --rule-policy 生成的本地 diagnostics.json（散列见两版 offline-repeat.json）。不公开原始日志、私有输出或连接参数。

    python3 audit_ddl_locations.py "$SOAR_ARCHIVE" "$BEFORE" "$AFTER" | diff - "$d/ddl-locations.json"

### 逐项证据和命令如何对应

所有行共享本页顶部的版本，按 evidence-index.json 的 category 选命令，key 定位对应条件；没有双版本字段的离线项不靠数据库补判。复现时用新目录 NEW_RUN，不能覆盖历史产物。

- 四表共同：`python3 replay_balance.py "$SOAR_ARCHIVE" "$MPA_SOAR_ORACLE" "$j" "$NEW_RUN" --java "$JAVA_HOME/bin/java"`。其中 release-rows.json 是每行验收条件与结果，acceptance-balance.json 给出观察来源。
- diagnostics：`python3 check_diagnostic_pairs.py "$MPA_SOAR_ORACLE" "$j" --isolated --java "$JAVA_HOME/bin/java"`。isolatedPair 按规则名找正反例；directCallbackOrdinals 与 inactiveCallbackOrdinals 分别索引 callbacks.json 中的 callbacks 和 inactiveCallbacks。特殊入口读 pair 与 controls。
- rewrites：`python3 check_rewrite_lifecycle.py "$MPA_SOAR_ORACLE" "$j" --java "$JAVA_HOME/bin/java"`。lifecycleOrdinal 索引 cases，offline 用源行号查 rewrite-inputs.json，live 按 source 和 ids 查两版实际效果。组合次序另查 P18。
- indexes：`python3 check_live_indexes.py --union "$d" "$j"`。catalogOrdinals 查两版 catalog-boundaries 的 cases，dualMysql 指明额外报告；I01、I02 的无字典候选单独按 offline 核对。
- dispatch：`python3 check_live_dispatch.py "$d" "$j"`。replay 为离线台账字段，dualMysql 为在线证据位置，不把纯配置项冒充真库测量。
- 真库回归命令（项目根目录）：先确认专用 Docker 的虚拟盘位置并配置测试环境与固定二进制，再执行 `mvn -o -Pit test-compile failsafe:integration-test failsafe:verify`。普通无库单测不构成真库验收，未提供固定二进制导致的跳过也不算通过。
