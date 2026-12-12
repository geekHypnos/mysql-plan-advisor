# 固定版 SOAR 对照：workload 双版本验收

SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b；Java JAR SHA-256 `d2926b075ed0ad5d5eb820767f355e48556c2a5b811ff707cbb21b521ea2b2b8`。不分发 JAR。1,909 项 Java 单测、112 项 Python 测试、[15 套 30 项集成测试](integration.json)通过。集成测试无跳过。

**发布判断：可按已验证范围发布，不应标注“与 SOAR 完全等价”。** [逐项证据](evidence-index.json)与[原始逐项条件](../../parity/current-entrypoints.csv)按 category 和 key 关联。以下按入口分类，不把入口数当作等价率。

|分类|清单|workload|仅 SDK|无入口且上游有效|上游未启用或空操作|
|---|---:|---:|---:|---:|---:|
|诊断|125|123|0|0|2|
|注册改写|23|20|0|0|3|
|索引行为|21|21|0|0|0|
|分派、配置及直接调用|19|19|0|0|0|

JOI.003、JOI.004 上游未启用；innull、or2union、join2sub 上游不改写。未把这些行当作有效优化。直接函数不并入 23 个注册名。部分行为需要字典、显式开关或有序输入。

## 复核结果

- [诊断](regression.json)：1,037 个输入的最终规则编号和等级集合一致，不代表原始回调、重复次数或偏移量相同。[116 组独立正反例](isolated.json)另计，7 个特殊入口另查[逐行记录](ledger/release-rows.json)。[两轮 21 份离线摘要](offline-repeat.json)一致。
- [90 条改写输入](rewrite-inputs.json)：4 条全文一致、41 条词法一致；固定版 8 条无输出、2 条命令错误。其余 35 条中，19 条上游没有实质变化，10 条另测字典或显式预览，2 条原 SQL 无效，4 条固定版会改变结果。详见[逐规则真库对照](rewrite-index.json)。不可把显式预览当成安全优化；写操作和 DDL 仅由隔离夹具执行。
- [格式化和终止符](surface.json)：34 条复测通过，其中 4 条为组合；两版均核对 5 条表达式标签。详见[修复前后](../2026-12-12-surface/README.md)和 [JOIN 的 OR 合并](../2026-12-12-or-joins/README.md)。
- 索引：[8.0.20](8.0.20-catalog-boundaries.json) 和 [8.0.44](8.0.44-catalog-boundaries.json) 各 64 例。固定版展示 62 条相同，另 2 条上游报错，不能用关闭 EXPLAIN 的控制替代。实际推荐 38 条一致、24 条不同、2 条不可比。最初 25 条差异实建后，Java 检查行数更少 14 条，持平 11 条。独立 12 条外连接别名用例展示全部一致，实际建议 2 同 10 异，未实测这 12 条的收益。保留按别名分别选键等差异，不为模拟展示而更改物理建议。
- [动态分派](dispatch-index.json)与[权限不足、指标核对](8.0.44-counters.json)分开判断。默认不执行候选。指标缺失不能记零。

## 一个直接可测的优化

300,004 行合成数据；YEAR 等值条件改为半开日期范围。程序报告原文和候选均为 74 个结果组，结果相同。访问路径由 ALL 转为 ix_trip_day 的 range。以下为交错 8 对的语句级 ROWS_EXAMINED 与服务器耗时中位数，非 EXPLAIN 估算值。仅表示该夹具，不外推到其他 SQL。

|MySQL|实际检查行数 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|37.013 → 3.759|
|[8.0.44](8.0.44.json)|300,004 → 5,477|29.485 → 3.009|

在 benchmarks/business-sql/parity 复核同一构建（SOAR_ARCHIVE 为固定源码归档）：

    d=../acceptance/2026-12-12-workload
    j=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
    python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$d" "$j" | diff - "$d/rewrite-index.json"
    python3 audit_build.py "$d" "$j" | diff - "$d/evidence-index.json"
    python3 check_surface.py "$MPA_SOAR_ORACLE" "$j" --java "$JAVA_HOME/bin/java" --require-match | diff - "$d/surface.json"
