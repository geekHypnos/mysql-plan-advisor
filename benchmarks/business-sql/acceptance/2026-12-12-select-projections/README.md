# SELECT 投影组合与固定版 SOAR 验收

固定提交 `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`，受测 JAR SHA-256 `ebf233dacb98beaf832500d3a12e36b67e1dad9bf019c6aece2ac068d30bf491`。仅保存合成夹具、公开样本的脱敏证据和校验值，不保存 JAR、连接信息、原始通用日志或私有输出。

## 组合改写

[8.0.20](8.0.20-metadata-rewrites.json) 和 [8.0.44](8.0.44-metadata-rewrites.json) 的 `selectProjectionRoutes` 为本地设计的七个对照，并非上游原始用例。应用以只读账号运行 workload analyze，反序指定规则，先展开投影，再检查去重、计数。每版总计读取 10 次表定义、9 次零行列信息，原 SQL、候选和 EXPLAIN 执行次数均为 0。独立夹具核对预期 SQL 后，才比较原文和每一个成功版本的列标签、类型和包含重复行与 NULL 的结果多重集。此路径不报告速度提升。

|编号|验证结果|
|---|---|
|923、924|展开 x.* 后，主键可证明唯一时去掉 DISTINCT；无此证明则保留。924 强行删除 DISTINCT会把 2 行变成 3 行。|
|925、926|内连接可改 COUNT(*)；左连接无匹配时右列补 NULL，保留 COUNT(y.id)。926 若强改，第二组从 0 变成 1。|
|927、928|无星号时第一步跳过。独立可证明的计数或已展开的完整投影去重仍从原文生成版本 1。|
|929|WHERE 排除右侧 NULL。中间去重步骤不适用，计数步骤仍读取版本 1；证据同时定位该版本的计数列和 WHERE 条件。|

## 复核

在 `benchmarks/business-sql/parity` 下，SOAR_ARCHIVE 指向固定源码包，j 指向同一受测构建：

~~~sh
d=../acceptance/2026-12-12-select-projections
j=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
python3 check_metadata_rewrites.py "$SOAR_ARCHIVE" --evidence "$d" --require-local-routes-for-jar "$j" --require-write-projections --require-select-projections
python3 check_sampling_budget.py "$d" "$j"
python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$d" "$j" | diff - "$d/rewrite-index.json"
python3 audit_build.py "$d" "$j" | diff - "$d/evidence-index.json"
~~~

## 同构建结论

Java 单测 1,891 项、Python 检查 96 项、[集成 15 套 30 项](integration.json)通过。固定版与本程序的[两轮离线回放](offline-repeat.json)逐份可复现，不代表两个程序互相等价。[125 个注册示例](registry.json)、[113 个语法样本](grammar.json)的诊断编号集合和等级一致；另有[隔离控制](isolated.json)。

[188 项逐行索引](evidence-index.json)中，183 项有 workload 入口，未发现只在 SDK 或缺少入口的活跃项。固定策略未启用 JOI.003、JOI.004；innull、or2union、join2sub 是固定版空操作。以下差异不作为等价通过：

- [90 个离线改写输入](rewrite-inputs.json)中，4 个文本相同、41 个仅词法差异；31 个未生成本地候选中 19 个上游未实质改写、10 个另有显式预览、2 个被拒绝。另有 4 个恒真条件改写会改变结果，8 个上游无输出、2 个上游 CLI 报错。[逐规则证据](rewrite-index.json)区分执行效果和预览。
- [8.0.20](8.0.20-catalog-boundaries.json)、[8.0.44](8.0.44-catalog-boundaries.json)每版的 64 组物理索引建议：37 一致，25 存在外连接、同表多绑定或跨表列归属差异，2 个上游错误无法比较。仅用于对照的展示 62 一致，不用于实际建索引。[边界说明](../2026-12-12-release-audit/README.md)。

独立 YEAR 对照使用 300,004 行合成数据，每版交错测量 8 对，结果均为相同的 74 组。全表扫描变为 ix_trip_day 范围扫描。下表是语句级 ROWS_EXAMINED 和服务器耗时的中位数，不是投影改写的收益。

|MySQL|检查行数 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|37.596 → 3.792|
|[8.0.44](8.0.44.json)|300,004 → 5,477|30.286 → 3.028|
