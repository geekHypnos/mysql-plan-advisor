# MySQL Plan Advisor

**简体中文** · [English](README.en.md) · [v0.7.1](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.7.1) · [CLI & SDK](REFERENCE.md)

[v0.7.1 验收报告](benchmarks/business-sql/acceptance/2026-12-25-business-coverage-v071/README.md)：分组计数受检预览及销售报表索引审核。在 33 条去重回放模板上，固定策略可给出索引建议的模板从 13 条增至 26 条；没有新增自动改写推荐。

[v0.7.0：年度订单计数](benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/orders.md) · 显式 `--auto-shape yearCount`，仅限隔离只读回放。日期索引场景获益，无日期索引时未推荐。

v0.6.7：修复验收测试将耗时小数误判为 SQL 泄漏的问题，复核 8 项 SOAR 行为差异。运行时代码不变。[离线验收报告](benchmarks/business-sql/acceptance/2026-12-25-soar-fixed-v067/README.md)

[第一批 QAN 离线评估](benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/README.md)：已审核 29 条公开样本，暂无匹配快照；未扩大自动执行。

v0.6.6：分开不同 JOIN 边的索引候选，识别相关子查询内表查找列，离线跟踪同名表重建；未扩大自动执行权限。 [验收报告](benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v066/README.md)

[v0.6.5：单表整数过滤条件下的 COUNT 改写预览，不自动执行](benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v065/README.md)

[v0.6.4 验收报告](benchmarks/business-sql/acceptance/2026-12-23-soar-effective-v064/README.md)：范围比较诊断与计划阈值修复。三版真库对照见报告，SOAR 限定场景已验证 175/183，8 项部分覆盖。

用 Java CLI 或 SDK 找出最值得优化的 MySQL 查询。按累计耗时排序，结合 SQL 语法树和执行计划定位问题。对支持的查询，程序可以生成改写 SQL，在隔离库比较结果、检查行数和耗时，并解释为什么推荐或跳过某个方案。

## 快速开始：不需要数据库

在项目根目录使用 JDK 21 或更高版本和 Maven Wrapper。下面的示例直接读取仓库中的合成样本，无需安装 MySQL、Docker 或 Percona Toolkit。

```sh
./mvnw package
JAR=target/mysql-plan-advisor-0.1-SNAPSHOT.jar
java -jar "$JAR" workload --digest src/test/resources/workload/json.fixture.json --top 2
```

预期看到两个模板。第一名执行 2 次，累计耗时 10.000003 秒，占报告总耗时的 55.56%。这是历史耗时占比，不是预计可节省的时间。离线审核不会执行 SQL。

换成自己的数据时，使用按指纹分组的 pt-query-digest JSON 报告。添加 `--format json` 可输出机器可读结果。

## 按任务选择命令

| 任务 | 命令 | 数据库访问 |
|---|---|---|
| 聚合 MySQL FILE 慢日志 | `slowlog` | 离线 |
| 按累计耗时排序并审核模板 | `workload` | 默认离线 |
| 审核一条 SQL 或设置 CI 门禁 | `audit` | 离线 |
| 解读已有的 SQL 和 JSON 计划 | `inspect` | 离线 |
| 获取估算计划和索引建议 | `analyze` | 读取元数据和 EXPLAIN，不运行查询 |
| 查看实际执行计划 | `verify` | **执行 SELECT** |
| 比较原文与自动改写 | `compare --auto-optimize` | **执行原文和获准候选** |

运行 `java -jar "$JAR" <命令> --help` 查看参数。趋势巡检 `watch` 和本地报告服务 `serve` 见[操作指南](docs/operations-plan.md)。

## 比较一条慢 SQL

假设隔离测试库 `app` 有一张 InnoDB 表 `orders`，其中 `id` 是整数主键，`created_at` 是 DATETIME。将下面的查询保存为 `query.sql`：

```sql
SELECT id FROM orders WHERE DATE(created_at) = '2024-02-29';
```

使用独立只读账号，从标准输入提供一行密码。第一条命令只分析，第二条会实际执行查询。将私有报告保存到一个不存在的新文件，不要提交到 Git。

```sh
java -jar "$JAR" analyze --sql-file query.sql --format json \
  --url jdbc:mysql://localhost:3306/app --user reader --password-stdin

java -jar "$JAR" compare --auto-optimize --isolated-readonly \
  --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
  --sql-file query.sql --save-json evidence.json
```

当列类型和日期数据满足条件时，程序可以把日期函数改成半开区间，让优化器有机会使用范围扫描：

```sql
SELECT id FROM orders
WHERE created_at >= '2024-02-29' AND created_at < '2024-03-01';
```

查看 `optimization.decision`。只有 `RECOMMENDED` 才指定唯一赢家。若结果不一致、缺少计数或没有明显收益，程序会报告原因。一次快照上的结果一致不等于对所有数据证明了等价。

## 和小米 SOAR 一样吗？

不是完全等价的替代品。下表按[固定版 SOAR 对照报告](benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/README.md)（`c12ae96`）统计。

| 功能 | SOAR 清单 | 当前支持情况 |
|---|---:|---|
| SQL 语句审核 | 82 类 | 82 类均有审核入口 |
| 诊断规则 | 125 项 | 123 项有入口；上游未启用 `JOI.003`、`JOI.004` |
| 自动改写 | 23 项 | 20 项有行为；上游 `innull`、`or2union`、`join2sub` 原样返回 |
| 索引建议 | 21 项 | 全部有入口 |
| 执行分派 | 19 项 | 全部有入口 |

82 类语句单独统计。其余 188 项中，183 项有 workload 入口。能审核不等于能安全执行改写，也不代表实际建议相同。历史每版 64 个索引场景中，物理建议 38 同、24 异、2 个上游报错。

## v0.6.3：按列合并 OR，验证正向 IN


[验收报告](benchmarks/business-sql/acceptance/2026-12-23-automatic-v063/README.md)

在隔离只读库使用 `compare` 或授权的 `workload --mode compare`，显式加上 `--auto-optimize --isolated-readonly` 和一种形态：

- `--auto-shape orKeys`：单表最多两列，按所属列合并等值条件；不会扩大默认 rows 的执行范围。
- `--auto-shape semiKeys`：正向 IN 可无内层过滤，或使用同键两项等值 OR、整数 IN。先去重内键，不删除外层重复行。

样本实测不等于已覆盖整条 SOAR 规则，结果一致也不保证更快。详见 [准入和报告](REFERENCE.md#v063)。

## v0.6.2：把三类 SOAR 改写交给真库验证

[三版本验收与未覆盖项](benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/README.md)

在上面的单条比较命令或 `workload --mode compare` 中加一个 `--auto-shape`：

|形态|对应规则|比较内容|
|---|---|---|
|`joinKeys`|or2in|内连接 WHERE 中同一列的多个等值条件合并成 IN|
|`semiKeys`|sub2join|正向 IN 子查询先过滤，再按内键去重后连接，保留外表重复行|
|`groupFilter`|having|精确文本分组键的 IN 下推，保留原 WHERE 的括号和完整键升序|

只在隔离只读库执行。每次最多 10 个模板，每个模板仅比较一个候选。空结果或计量不全不推荐。公开输出不含 SQL；获取完整改写见[示例和限制](REFERENCE.md#automatic-shapes)。这些是受限的自动验证路径，不代表 SOAR 所有参考改写都能安全执行。

## v0.6.1：加上索引以后，这条查询真的变快了吗？

[本地验收与覆盖率](benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md)

在**同一隔离实例**准备两个静止的 schema。两边同名表结构相同，只在第二个库多建一个普通索引。账号只能读两个副本及所需的计数表。沿用上面的 SQL 文件：

```sh
java -jar "$JAR" compare --auto-optimize --isolated-readonly \
  --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
  --index-schema app_indexed --expect-index idx_created_at \
  --sql-file query.sql --format json --save-json private-new.json
```

看 `dualCompare.rounds` 的计划、实际检查行数和服务端毫秒，再看 `edges`、`readVerdict`、`uncertainEdges`。A/C 是两库的原文，B/D 是两库的同一改写。没有唯一安全改写时只比较 A/C。仅限单表显式列投影（rows）和受限分组（`--auto-shape group2`）。两种布局最多分别执行 36 / 72 次样本，另有元数据、日期合法性检查（可能扫描整表）、计划和计数请求；共用 120 秒。不会建索引或测试写入。结果相同不等于两库数据相同，也不能证明索引是提速的唯一原因。[详细限制与退出码](REFERENCE.md#dual-index)

## v0.6.0：哪些查询可以共用索引？

准备 `digest.json` 和独立核实的目标配置 `isolated.json`。配置中需要来源库、只读账号和获准样本的 SHA-256，详见[配置示例](REFERENCE.md#workload-profile)。

```sh
java -jar "$JAR" workload --mode analyze --digest digest.json --top 20 \
  --target-profile isolated.json --password-stdin --isolated-readonly \
  --soar-index-advice --index-summary --format json
```

- `indexSummary.groups` 只归并物理定义相同的索引，按待验证模板的累计耗时和调用次数排序。不会执行索引 DDL。
- `needsTestCoverage` 对模板去重。例如 A 和 B 分别耗时 70 秒和 20 秒，即使 A 还涉及另一个索引，总计仍是 90 秒。
- [独立索引实验](benchmarks/business-sql/auto-optimize/README.md)只使用固定合成数据，分别测量原文、仅改写、仅加索引及两者联合的效果，另报建键时间、空间和写入成本。它不接受业务连接。

## Java SDK

```java
var sdk = new advisor.core.MysqlAdvisor();
var report = sdk.analyze(connection, sql, advisor.core.AnalyzeOptions.DEFAULT);
String plan = sdk.explain(connection, sql);
```

## 验证范围与参考资料

v0.6.5 在 MySQL 8.0.20、8.0.44 和 8.4.4 上完成验收。合成实验不代表生产收益。GitHub Release 提供源码，不附带 JAR。

- [完整 CLI 与 SDK 参考手册（中英文混排）](REFERENCE.md)
- [三版本验收报告](benchmarks/business-sql/acceptance/2026-12-15-index-v06/README.md) · [JSON](benchmarks/business-sql/acceptance/2026-12-15-index-v06/index-v06-summary.json)
- [已支持的能力与限制](docs/optimization-backlog.md)
