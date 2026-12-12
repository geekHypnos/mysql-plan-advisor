# 外连接、自连接与固定版 SOAR 同构建验收

固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b。受测 JAR SHA-256 `707590531c65e7d197c6a779d07033a377c2b2f8c028f476deb9b3ec103b84b9`。仅两个文件名含 alias-before 的报告来自上一版 JAR `baa5804cf1468a0cb902ae31332ad9b594dc6093ac69eca686a4036fcf5d744c`，用于回归对照；不计入本次通过数。

1,903 项 Java 单测、108 项 Python 测试通过；[15 套双版本集成测试](integration.json)共 30 项，未跳过。[188 项逐项记录](evidence-index.json)区分上游未启用、无操作、观察到了输出以及真正验证了效果，不是 188 项完全等价的结论。

## 索引差异

[8.0.20 修复前](8.0.20-alias-before.json)与[修复后](8.0.20-catalog-boundaries.json)、[8.0.44 修复前](8.0.44-alias-before.json)与[修复后](8.0.44-catalog-boundaries.json) 的 aliasJoins 使用同一份合成数据、SQL 和固定版 DDL。每版 12 例中，修复前只有 2 条与固定版相同；修复后对照输出 12 条都一致，物理候选则逐条保持不变（2 条一致、10 条不同）。没有在这 12 条上测量执行收益。

* 201–204：左右外连接及等号两侧互换。固定版按表达式顺序合并为 (a,b) 或 (b,a)，不能按左右表顺序猜。
* 205–206：两侧同列与 USING，去重后只有一个键。
* 207–210：WHERE 过滤和 ON 连接分开；x.a=y.b AND x.c=y.a 按操作数顺序去重为 (a,b,c)，不是把别名各自的列依次拼成 (a,c,b)。
* 211：已有 (a,b) 时固定版没有新增建议，但查找侧 y(b) 不被其左前缀覆盖，实际建议保留。
* 212：三表查询分两条连接边，固定版不能把第二条边上的 c 加在第一条的 (a,b) 后面。

原 cases 仍为每版 64 例：物理建议 38 一致、24 不同、2 条上游报错。固定版展示 62 一致、2 条不可比；另行关闭上游 EXPLAIN 的 2 个控制不替代原结果。indexEffects 固定复测[最初 25 条差异](../2026-12-12-index-effects/README.md)：14 条本项目实际检查行数更少，11 条持平，包括已修复的 #148。不能将此结果外推到新增的 12 条。

## 诊断和改写

[离线回归](regression.json) 1,037 个输入，按可见编号和等级核对；[重复回放](offline-repeat.json) 21 份摘要一致。增加了对[别名](aliases.json)、[成员谓词](membership.json)的明细及位置校验。没有把 1,037 个输入当成规则数。

[改写逐项核对](rewrite-index.json)包括元数据规则的禁用、首次、第二次和反例。第二次被准入拒绝的情况另核对 SDK 预检，不能当作在线改写通过。28 个成员子查询的正常候选经夹具核对标签、类型和结果；固定版对照文本另有 12 例改变结果，6 例相同，6 例错误 1052，4 例错误 1054。对照文本不能直接替代正常候选。见[预览](subquery-references.json)、[8.0.20](8.0.20-subqueries.json)与[8.0.44](8.0.44-subqueries.json)。

独立 YEAR 例基于 300,004 行合成数据，原文与改写均为 74 个结果组，全表扫描转为 ix_trip_day 范围扫描。每版交错 8 对，以下是语句级 ROWS_EXAMINED 和服务器耗时中位数。

|版本|检查行数 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|36.754 → 3.868|
|[8.0.44](8.0.44.json)|300,004 → 5,477|31.021 → 3.173|

从 benchmarks/business-sql/parity 使用对应 JAR 复核归档：

    d=../acceptance/2026-12-12-join-edges
    python3 audit_build.py "$d" ../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar | diff - "$d/evidence-index.json"
    python3 -m unittest discover -q
