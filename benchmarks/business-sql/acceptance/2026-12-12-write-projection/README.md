# 写入型 SELECT 的元数据预览与同构建回归

固定 SOAR `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`，本次受测 JAR SHA-256 为 `9014af4d3773e4138fcb52067a192a07295a8795c5d2f0e4a43a291d625fc132`。不归档二进制、私有报告、连接配置或原始通用日志。

## 应用实际做了什么

在本库、已确认样本、隔离只读连接上使用 `workload --mode analyze --soar-rewrite insertcolumns,star2columns`。反序指定也先展开 SELECT 来源，再补写目标列。第二步证据相对第一步输出定位。应用没有执行写入或 EXPLAIN。下表的写入效果由夹具管理员核对完整 SQL 后在一次性 MySQL 中分别执行、回滚；不是应用返回的实测收益。

[MySQL 8.0.20](8.0.20-metadata-rewrites.json) 和 [MySQL 8.0.44](8.0.44-metadata-rewrites.json) 均通过。每版 909–917 共 7 个写入对照、2 个宽度反例。914–917 四条合计 8 次 SHOW CREATE TABLE、7 次 LIMIT 0，按应用账号核对通用日志。8.0.44 另核对不可见列默认值。

|本地用例|两版观察|
|---|---|
|909–912|多行 VALUES、REPLACE SELECT、生成列 DEFAULT 结果一致；缺目标列报 1136，不生成候选。|
|913|常量 UNION ALL 含 NULL，现可补目标列。受影响 3 行，最终 2 行。此前拒绝源于投影中的 NULL，并非缺少 FROM。|
|914|限定星号、UNION ALL、REPLACE 主键冲突。原文、中间版和最终版均影响 3 行，最终 2 行。|
|915|单表 INSERT SELECT，同样核对三版，均影响 1 行，最终 2 行。|
|916|来源 2 列、目标 3 列。原语句报 1136，两步均拒绝，不发布中间版。|
|917|显式目标列不重复添加。只展开来源，原文和候选均影响 3 行，最终 2 行。|

上述为本地扩展，不增加 SOAR 90 个离线样本的分母。固定版 12 条需字典对照中每版 10 条结果相符、2 条原 SQL 无效。写入回归不等于任意写入可自动执行。

## 全量回归

Java 单测 1,876 项、Python 检查 93 项和 [15 套集成测试 30 项](integration.json)通过。固定版与 Java CLI [离线回放两轮](offline-repeat.json)，21 对输出逐字节相同。[125 个注册示例](registry.json)、[113 个语法样本](grammar.json)编号与等级一致。另核对 [116 对隔离用例](isolated.json)与常规触发/不触发结果。

[逐项证据](evidence-index.json)包含 125 个诊断、23 个改写、21 个索引行为和 19 个分派。183 项有 workload 入口，其余 2 项固定版未启用、3 项空操作。这是入口统计，不是等价率。[改写证据](rewrite-index.json)包括刻意改变语义的预览。两版每版 64 个索引样本中，实际物理候选 37 个一致、25 个不同、2 个上游报错。仅供对照的展示为 62 个一致，不能替代物理候选。[差异归因](../2026-12-12-release-audit/README.md)仍适用。

独立的 YEAR 查询在 300,004 行合成数据上交错测量 8 对，均得到相同的 74 组结果，ALL 变为 ix_trip_day 上的 range。语句级 ROWS_EXAMINED 与服务器耗时中位数如下；不用于推断写入性能。

|版本|检查行数 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|37.275 → 3.856|
|[8.0.44](8.0.44.json)|300,004 → 5,477|28.150 → 2.995|

从 `benchmarks/business-sql/parity` 复核，SOAR_ARCHIVE 指向固定版源包，须使用受测构建：

~~~sh
d=../acceptance/2026-12-12-write-projection
j=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
python3 check_metadata_rewrites.py "$SOAR_ARCHIVE" --evidence "$d" --require-local-routes-for-jar "$j" --require-write-projections
python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$d" "$j" | diff - "$d/rewrite-index.json"
python3 audit_build.py "$d" "$j" | diff - "$d/evidence-index.json"
~~~
