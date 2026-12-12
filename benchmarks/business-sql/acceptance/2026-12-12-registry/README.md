# SOAR 固定版审核 · 注册示例、逐条隔离与双版本回归

固定提交 `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`。本次 Java 构建 SHA-256：`275479884b9973a9b0ed0f44f7e3d9a3e7d4e84a4f9e09f76b3533c3571345fd`。仅归档合成或公开用例的证据；不包含 JAR、目标连接信息、原始服务器日志和私有报告。

## 如何理解 125 个诊断编号

|对照|结果|证明的范围|
|---|---|---|
|[注册示例](registry.json)|125/125 个示例结果一致|从固定源码中取 Case，保留重复、错误语法和说明文字。120 个不同输入，96 个示例实际触发自身编号。|
|[语法边界](grammar.json)|113/113 条结果一致|[输入](../../parity/direct/grammar-cases.txt)覆盖派生表别名、条件逗号、保留字、具名及匿名主键、唯一键和 CHECK。53 条有离线语法提示，不是真库错误。|
|[常规正反例](ledger/balance-controls/diagnostic-pairs.json)|116 对|114 对默认，2 对另设忽略项。逐条对照完整可见编号和等级，不只检查目标项。|
|[隔离正反例](isolated.json)|116 对|逐个仅保留目标编号，两端同时忽略其余 124 个注册编号及额外的 ERR.000；触发与不触发、等级和目标证据与常规回放一致。|
|[字典规则 8.0.20](8.0.20-plan-dispatch.json) · [8.0.44](8.0.44-plan-dispatch.json)|每版 4 对|打包后的 workload 审核主键赋值 CLA.016、ALTER 后 LOB 数量 COL.007、比较域 ARG.003、分组键 GRP.001。核对有无命中、位置和权限边界。|
|[其他通路](ledger/release-rows.json)|3 对|ALT.002 要求原始有序脚本；LIT.004 和 TBL.008 要区分直接回调与固定版默认分派。|
|上游未启用|2 项|JOI.003、JOI.004 不计为本地阳性。|

上表的输入集有重叠，不应相加作为规则分母。按不同通路分解，116 + 4 + 3 + 2 = 125。字典规则的固定版参照来自[回调与字典回放](ledger/acceptance-balance.json)，另用两版真库检查本地命令；不是逐条在业务库运行上游。普通规则的输入只有在单独的固定策略下才模拟上游。派生表缺少别名和字段级 PRIMARY KEY 后接列清单时，固定版解析失败；Java 只隐藏依赖该语法树的建议，保留独立的词法证据。固定解析器只得到部分建表定义时，列默认值、列注释和引擎检查仍可保留。兼容解析结果不交给 JDBC，也不成为改写 SQL。

## 同一构建的发布核对

本次 Java 单测 1,869 项、Python 检查 92 项及 [15 套集成测试 30 项](integration.json)全部通过。两版均使用专用外盘上的一次性 MySQL。字典正反例中，每版观察到 12 次 SHOW CREATE TABLE；未向服务器发送样本或 EXPLAIN，表结构、行数和字段值未变。

- [离线重复性](offline-repeat.json)：18 个既有输出和 3 个新增输出各独立生成两次，文件 SHA-256 逐对一致。349 个启发式输入编号及等级一致，21 个非零起点与[原文位置对照](../../parity/diagnostic-location-offsets.csv)一致。另有 [103 个语句样本](ledger/balance-controls/statement-diagnostics.json)、[107 个改写语句](ledger/balance-controls/rewrite-input-diagnostics.json)、[85 个索引输入](ledger/balance-controls/index-input-diagnostics.json)的诊断对照。
- [188 项证据索引](evidence-index.json)：125 个诊断、23 个改写名、21 项索引行为和 [19 项分派](dispatch-index.json)。183 项有 workload 入口，另 2 项未启用、3 项上游空操作；不能据此推导等价率。
- [改写真库证据](rewrite-index.json)与 [90 个离线输入](rewrite-inputs.json)：4 个完全一致、41 个词法一致；31 个默认无候选中 19 个固定版不变或仅词法变化，10 个补齐字典后结果一致，2 个原 SQL 无效。另有 4 个 alwaystrue 默认保留结果、显式预览复现上游改变结果的行为，8 个上游无输出、2 个上游报错。保留[写入及 DDL 副作用](ddl-effects.json)，不作为自动等价优化。
- [8.0.20 索引](8.0.20-catalog-boundaries.json)与 [8.0.44 索引](8.0.44-catalog-boundaries.json)：每版 64 个输入中，物理候选 37 个一致、25 个不同、2 个上游报错。兼容展示 62 个一致，2 个仍不可比较。另行关闭上游 EXPLAIN 的两条对照均一致，不覆盖原始报错。差异涉及外连接、自连接和 UNION 的列归属，详见[前次差异分析](../2026-12-12-release-audit/README.md)。展示参考不参与实际索引操作。

### YEAR 查询复测

300,004 行合成数据，按原始语句与日期范围候选交错实测 8 对；两版均返回相同的 74 组，计划由 ALL 改为 ix_trip_day 上的 range。以下是语句级 ROWS_EXAMINED 和服务器耗时中位数，不是计划估算。

|版本|检查行数 原 → 新|耗时 ms 原 → 新|
|---|---:|---:|
|[8.0.20](8.0.20.json)|300,078 → 5,551|36.597 → 3.784|
|[8.0.44](8.0.44.json)|300,004 → 5,477|29.955 → 2.948|

[8.0.20 撤权控制](8.0.20-counters.json)及 [8.0.44 撤权控制](8.0.44-counters.json)核对计数缺失时不展示提速。以上是固定样本的回归结论，不证明任意 SQL 的性能或语义等价。

### 复核命令

从 `benchmarks/business-sql/parity` 运行。SOAR_ARCHIVE 是固定源码包，SOAR_BIN 是同版本离线二进制，java 使用 JDK 21 或更高版本。两个 CLI 的离线回放均不需要数据库。报告只与该次受测构建绑定，重打包后不能把旧报告标成新结果。

```sh
d=../acceptance/2026-12-12-registry
j=../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
for name in registry grammar; do
  python3 audit_statement_diagnostics.py "$SOAR_ARCHIVE" "$SOAR_BIN" "$j" --corpus "$name" --require-match | diff - "$d/$name.json"
done
python3 check_diagnostic_pairs.py "$SOAR_BIN" "$j" --isolated | diff - "$d/isolated.json"
python3 check_live_rewrites.py "$SOAR_ARCHIVE" "$d" "$j"
python3 check_live_indexes.py --union "$d" "$j"
python3 check_live_dispatch.py "$d" "$j"
python3 audit_build.py "$d" "$j" | diff - "$d/evidence-index.json"
```
