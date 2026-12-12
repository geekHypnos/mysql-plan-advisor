# JOIN 索引策略修复与双版本回归 · 2026-12-12

固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b。当前 JAR SHA-256：
`5aec0366a3d14bed7f59a82c300b7b7ae7e14aea23671fef09c689e74161e442`。
前测仅使用 [上一构建](../2026-12-12-partition-review/README.md)，前测数据不计入当前构建通过数。
专用外盘 mysqlqa，临时容器数据用 tmpfs。1855 个单元测试、[14 套件 28 个集成测试](integration.json)均通过，无跳过。部分测试不是双版本参数化。

## 索引建议：测试通过不等于上游一致

|场景|8.0.20|8.0.44|每版结论|
|---|---|---|---|
|旧策略 #130、135|[前测](8.0.20-before.json)|[前测](8.0.44-before.json)|SELECT、UPDATE 都误合并 ON 和 WHERE|
|新策略，含阳性对照|[明细](8.0.20-catalog-boundaries.json)|[明细](8.0.44-catalog-boundaries.json)|33 一致，4 差异，2 不可比较；#130、135、136–138 一致|
|递归查询|[明细](8.0.20-recursive-index.json)|[明细](8.0.44-recursive-index.json)|6 条及阳性对照一致，阳性对照与上一行重复，不累加|
|采样及前缀|[明细](8.0.20-index-budget.json)|[明细](8.0.44-index-budget.json)|50% 选择性在 49/50/51% 阈值下分别保留、保留、排除；空表及超预算有原因|
|唯一键|[明细](8.0.20-unique-sampling.json)|[明细](8.0.44-unique-sampling.json)|4 种键，分别核对两策略真实聚合次数；排序假设不当实测|
|字典、名称、替换|[明细](8.0.20-catalog.json)|[明细](8.0.44-catalog.json)|重名 1061，替代键未安装不提供 DROP；另记录传统计划、会话 cost 和 trace|
|有序 DDL|[明细](8.0.20-fixed-soar-virtual.json)|[明细](8.0.44-fixed-soar-virtual.json)|建键前、建键后、删除后建议分别有、无、有|

- #111、112：LEFT/RIGHT JOIN，Java 不在保留侧仅因 ON 等值生成索引，SOAR 两侧都建议。
- #114、115：SOAR 按物理表合成 (a,b)，Java 按自连接别名、UNION 查询块分别保留 (a)、(b)。这些是明确的兼容差异，未计入一致。
- #133、134：INSERT/REPLACE SELECT，双方均建议 tickets(c)，但上游另报 ERR.002，不能算完整一致。
- 两套对照的源表快照均未变化。写语句只读元数据；需要实际安装、删除索引或验证冲突时，由测试管理员在隔离夹具操作，不是 workload 自动执行。

## 改写回归

[23 项改写证据索引](rewrite-index.json)包含非等价、拒绝、原文无效等情形；[DDL 副作用](ddl-effects.json)不作为自动执行授权。
公开 YEAR 查询用 300,004 行合成数据。每版交错实测 8 对，74 组结果相同，独立会话复核。计划均从 ALL 变为 range，使用已有 ix_trip_day，未新建业务索引。

|MySQL|实际 rows_examined 中位数|服务端耗时中位数|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|36.203 → 3.685 ms|
|[8.0.44](8.0.44.json)|300,004 → 5,477|27.754 → 2.915 ms|

仅对同版本、同夹具比较。不能将这条 SQL 的收益外推至其他 SQL，或据此宣布 SOAR 全量等价。

## 复核

项目根目录执行 `mvn -o package`。真库须先确认独立外盘实例、固定 SOAR 和 tmpfs，执行 `mvn -o -Pit failsafe:integration-test failsafe:verify`、`dual_workload.py` 和 `live_ddl_effects.py`。归档只取当次测试的公开证据，去掉授权信息；不复制私有报告、配置、原始日志或 JAR。以下命令在 benchmarks/business-sql/parity 下执行，JAR 必须与归档哈希一致，重新打包后若哈希不同需重采。

```sh
D=../acceptance/2026-12-12-index-policy
J=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
python3 check_live_indexes.py "$D" "$J"
python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$D" "$J"
```
