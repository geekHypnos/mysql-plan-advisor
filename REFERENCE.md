# MySQL Plan Advisor · CLI & SDK Reference

[简体中文](README.md) · [English](README.en.md)

[v0.6.2 验收](benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/README.md)：JOIN、子查询、分组改写及真库对照。[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.6.2)。

[v0.6.1 验收](benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md)：单条 SQL 双库只读对照。[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.6.1)。

[v0.6.0 本地验收](benchmarks/business-sql/acceptance/2026-12-15-index-v06/README.md)：跨模板索引归并、隔离四格读对照与单连接写成本。[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.6.0)。

[v0.4.0 三版本验收](benchmarks/business-sql/acceptance/2026-12-13-business-v04/README.md)：受限形态已通过本地验收，[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.4.0)。
[实施方案与操作指南](docs/operations-plan.md) · [已完成和仍缺的能力](docs/optimization-backlog.md)

[v0.3.0 三版本验收](benchmarks/business-sql/acceptance/2026-12-13-operations/README.md) · 新增 slowlog 原始日志聚合、audit 离线门禁、watch 本地趋势巡检和 serve 回环报告服务。verify 在原有 8.0 版本范围之外仅增加官方 MySQL Community 8.4.4，不代表所有 8.4 补丁均已验证。

## 分组计数及报表键 / Grouped counts and report keys (v0.7.1)

以下两个入口分开用，均要求受信任的来源库、完整样本哈希和隔离只读连接。密码从标准输入读取；私有报告路径须未被占用。

~~~sh
java -jar "$JAR" workload --mode analyze --digest digest.json --target-profile profile.json \
  --isolated-readonly --password-stdin --soar-rewrite countstar --format json \
  --include-sql --private-report private-count.json
java -jar "$JAR" workload --mode analyze --digest digest.json --target-profile profile.json \
  --isolated-readonly --password-stdin --soar-rule-policy --soar-index-advice --format json
~~~

- countstar 增加两个受限预览：单表 HOUR 分组与带显式别名的 COUNT(列)，以及按单列分组、HAVING COUNT(列)>整数。后者最多两条普通内连接边。只替换唯一可绑定且已证明非空的计数列；拒绝 DISTINCT、外连接补空、临时表和不确定归属。保留标签，不把聚合移入 WHERE。PENDING_VALIDATION 不代表已实测。
- 目录审核支持部分 SUM/AVG(列乘列)、ROUND、销售额占比、聚合排序及 HAVING 计数的报表。读取表结构不授权执行原始报表，也不对新增目录形态做抽样。固定策略对外层数值列大于独立单表 AVG(数值列) 的过滤可建议范围键。索引只是候选，不会自动应用。已有普通分析路径仍按原策略处理。
- 基准专用 A=benchmarks/business-sql/auto-optimize。将 A/ScreenShapes.java 用 javac -proc:none -cp "$JAR" -d "$OUT" 单独编译，用 java -cp "$OUT:$JAR" advisor.core.ScreenShapes 私有输入文件 运行。输入为匿名编号（例如 K01）到完整 SQL 的 JSON 对象，只打印可能的语法入口，不连接数据库，不表示已获授权。离线 business_gain 多实值审核需要 edits 上独立核定的 blockId 与 targetOrdinal（同一模板内稳定的目标 token 序号）；无证据不作模板级推荐。跨版本只有两端私有赢家文本摘要 sqlSha256 相同才可按同一赢家计零增量，否则 needsThreeWay 单列，不直接比较跨批毫秒。

[验收明细 / Evidence](benchmarks/business-sql/acceptance/2026-12-25-business-coverage-v071/README.md)

## 年度订单计数 / Annual count (yearCount)

仅限显式单库自动比较，会真实执行原文与程序生成的候选。示例：将 `select count(order_id) from orders where year(order_purchase_timestamp) = 2017` 保存为 query.sql。隔离只读副本，密码从标准输入读取，完整 SQL 只写新建私有文件。

~~~sh
java -jar "$JAR" compare --auto-optimize --auto-shape yearCount --isolated-readonly \
  --sql-file query.sql --url "$URL" --user "$READER" --password-stdin --format json --save-json private.json
java -jar "$JAR" workload --mode compare --auto-optimize --auto-shape yearCount --top 10 \
  --digest digest.json --target-profile profile.json --isolated-readonly --password-stdin \
  --format json --include-sql --private-report private-workload.json
~~~

只支持单表单一 COUNT(列) 和 YEAR(列)=四位整数，年份 1000–9998，日期为普通 DATE 或 DATETIME。保留 COUNT 参数与 NULL 语义，右端使用次年元旦的开区间。不支持 COUNT(*)、DISTINCT、其他条件、连接、分组、文本日期、TIMESTAMP 或自动建键。校验合法日期可能全表扫描；仅对照两条查询本身的服务端计时。未推荐时仍看检查行和每轮指标。详见[公开数据复现](benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/orders.md)。

Opt-in only. Both commands execute queries on an isolated read-only snapshot. Only the year filter changes; a nullable COUNT argument is preserved. No index is created. Full SQL is private. A full date validation scan can add overhead outside the timed queries.

## 自动生成、比较和推荐 SQL

在同一个隔离副本上比较程序生成的方案，不需要手填优化 SQL。下面的查询要求 orders.created_at 为 DATETIME、state 为整数、id 为有界列。把它保存为 query.sql：

    SELECT id FROM orders
    WHERE DATE(created_at)='2024-02-29' AND (state=1 OR state=2)

构建后使用独立只读账号，从标准输入提供密码。以下 compare **会执行原文和候选**：

    ./mvnw package
    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare --auto-optimize --isolated-readonly \
      --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
      --sql-file query.sql --save-json evidence.json

从 pt-query-digest JSON 按累计耗时选 Top 5 时，可先离线看原因，再用独立确认的样本和目标映射做实测：

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --digest digest.json --top 5 --auto-optimize --format json
    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --digest digest.json --top 5 --auto-optimize \
      --mode compare --isolated-readonly --target-profile isolated.json --password-stdin \
      --include-sql --private-report private-new.json --format json

程序分别尝试 DATE 半开区间、同列 OR 转 IN、两者组合。读取 optimization.decision：RECOMMENDED 才有唯一 winner；TIE、NO_GAIN、INCONCLUSIVE、RESULT_MISMATCH、NO_ELIGIBLE_CANDIDATE 均不指定赢家。批量报告不展示 SQL 正文；按同条私有报告内 _private.candidatePaths[winner] 对 **_private 对象** 解析 JSON Pointer。旧形态单条报告直接含 SQL；下列新形态只把原文和完整候选写入 --save-json 指定的私有新文件。不要公开上传这些原始报告。

<a id="automatic-shapes"></a>
### v0.6.2：SOAR 重点改写的单库实测

在本节开头两个在线命令的 `--auto-optimize` 后加 `--auto-shape joinKeys`、`--auto-shape semiKeys` 或 `--auto-shape groupFilter`，每次只选一种。保留隔离只读声明；不与双库、回放混用。批量使用有实值和独立授权的样本，`--top` 为 1–10。示例（每条单独保存）：

```sql
SELECT x.id FROM t x JOIN u y ON x.id=y.id WHERE x.id=1 OR x.id=2;
SELECT id FROM t WHERE id IN (SELECT id FROM u WHERE id=1);
SELECT state,COUNT(*) FROM Drivers WHERE col=1 OR col1=2
GROUP BY state HAVING state IN ('GA','TX') ORDER BY state;
```

- `joinKeys` / `OR_EQ_TO_IN`：两到三张显式别名内连接表，直接列投影；仅改 WHERE 的一个完整同列等值 OR，不改 ON。连接键整数类型、符号一致。
- `semiKeys` / `POSITIVE_IN_SEMIJOIN`：只接受整个 WHERE 为正向单键 IN，子查询限单表、直接整数键和受限过滤；拒绝相关引用和 NOT IN。不对外层做 DISTINCT。
- `groupFilter` / `GROUP_KEY_IN_PUSH`：单表直接键、COUNT(*)，VARCHAR(1–64) 且 utf8mb4_0900_bin；仅简单 ASCII 字符串。旧 WHERE 为空、单个整数等值或两个等值的 OR。只允许无排序或完整键升序，无 LIMIT。

在 `optimization.baseline` 和 `optimization.candidates[0]` 下对照 `accessPlan`、`rowsExaminedMedian` 和 `serverMsMedian`。计划块编号仅属于各自计划，不能按序号配对。估算行数不是实际检查行。预热一对，正式八对；结果相同且非空、至少六次获胜、中位耗时至少减少 1 ms 且 10%、检查行中位数不增加才可推荐。没有候选时看 `verification.detailCode` 或 `optimization.skips`，计量不足时看各轮原因。单条私有报告读取 `_private.candidateSql[0]`，批量在对应 `items[]` 下读取。请使用新文件。

候选中的 `soarRule` 标识固定版规则，`planNotes` 和文本使用相同的提示码。原计划有 FirstMatch 时标 `FIRST_MATCH`；仅候选观察到物化时标 `MATERIALIZATION`。只有能够配对、块号明确相同、访问方式和实际选键相同才标 `SAME_ACCESS`。无法可靠配对时标 `UNPAIRED`，分别查看两侧证据。这些提示不参与推荐打分。

<a id="dual-index"></a>
### v0.6.1：只读双库对照 / Read-only index comparison

两库由操作者提前从相同数据准备、更新统计并停止写入。仅在 K1 多建一个非唯一、可见、完整列、升序 BTREE，不能用已有左前缀覆盖的冗余键。不是两台服务器；不接受第二个 URL、URL 参数、跨库表名、占位符、任意候选或 DDL。只给同一账号直接 SELECT 权限（含 performance_schema.threads 和 events_statements_history），不授予角色或写权限。未启用计数 consumer 时程序不会替你开启。

从 [中文示例](README.md) 或 [English example](README.en.md) 开始。两个参数必须和 `--auto-optimize --isolated-readonly` 一起使用。默认 rows，不支持星号；显式 group2 可用经过证明的 COUNT(*) 等分组聚合。无额外全表校验；原查询及既有日期合法性证明仍可能扫描全表。SQL 文件至多 64 KiB。每条语句上限 5 秒，单次最多 10000 行 / 2 MiB。单行密码仅从 stdin 读取一次。

每轮新开两个只读一致性快照，先 K0 后 K1，再反序。每格预热一次、正式八次；筛选不试跑。检查 A→B、C→D 的同库改写，A→C、B→D 的跨库变化，A→D 的联合变化。跨库没有配对胜次。时间阈值同时要求至少 1 ms、10%，且检查行不能增加；AB/CD 还要求至少 6/8 胜。AC/BD 的收益要求实际选中新键。优先读 `reasonCodes`、逐边状态、`evidenceCompleteness` 及 `uncertainEdges`；部分证据只能用于不依赖缺失项的判断。核对时间 `dataCheckMs` 已包含在测量中，不重复相加。只读工具不测写入成本。

Exit 0 means an observation finished, **not** that it improved. Exit 1 means invalid SQL, failed checks, incomplete execution or an output failure; exit 2 means invalid options. Public reports omit SQL, identifiers and result rows. Use a new private `--save-json` path for `_private.sourceSql` and, when available, `_private.candidateSql`. Keep it out of Git. Remove both new options to return to the original single-schema comparison.

### 跨模板索引汇总（v0.6.0）

只读分析同一目标库时，使用以下命令查看哪些模板需要验证相同的索引。复用已授权的样本和本次字典读取，不执行索引 DDL。

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --mode analyze \
      --digest digest.json --top 20 --target-profile isolated.json --password-stdin \
      --isolated-readonly --soar-index-advice --index-summary --format json

- `indexSummary.groups` 中 K1、K2 按待验证来源的累计秒数、调用次数降序排列。只合并相同物理定义，前缀重叠只提示。来源中的 `roleId` 是批内表角色，`evidenceRef` 是指向本报告的 JSON Pointer；已覆盖的来源可能只有模板引用。
- `totalSeconds`、`calls`、`checksums` 只统计 NEEDS_TEST 来源；`sourceTotals` 包含已覆盖及证据不足的来源。MIXED 表示同一键在不同来源下的判断不同。定义漂移时标 DEFINITION_CHANGED，不计入待验证热度。
- `needsTestCoverage` 对 checksum 求并集，分母为全部有效导入模板及其累计秒数，含未入选模板。**这是涉及的查询耗时，不是预计节省的时间。** 例如 A、B 共用一键，分别耗时 70、20 秒，即使 A 还需要另一键，整体仍只计 90 秒。详见[设计与范围](docs/superpowers/specs/2026-12-15-workload-index-lab.md)。

### v0.6.0：如何验证索引是否值得加

`--index-summary` 负责找出值得优先验证的索引，不在连接的业务库建键或写入。另有[独立索引实验](benchmarks/business-sql/auto-optimize/README.md#v06-三版读侧对照)，只接受项目内固定合成样本。程序分别测量原文、只改 SQL、只加索引和联合方案，区分实际检查行数和估算行数；单独给出建键耗时、分配空间与写入成本。出现读快写慢、结果不一致、计数缺失或反序冲突时保留对应结论，不自动部署。

### v0.5.0：分组、深分页与双样本回放

[本地验收记录](benchmarks/business-sql/acceptance/2026-12-15-group-page-v05/README.md) · [语义与限制](docs/superpowers/specs/2026-12-15-group-page-replay.md)。这些开关不改变原有形态。程序只生成和比较候选，不替换业务 SQL。

- `group2`：例如 `SELECT o.tenant_id,o.state,COUNT(*) AS n,SUM(o.amount) AS total FROM orders o WHERE o.active=1 GROUP BY o.tenant_id,o.state HAVING o.tenant_id=7 AND COUNT(*)>=2`。只移动已证明的整数分组键等值条件；保留聚合过滤。冲突、纯冗余不执行候选。低筛选性下回表可能更慢。
- `page2`：例如 `SELECT o.id,o.payload FROM orders o ORDER BY o.created_seq DESC,o.tenant_id ASC,o.id DESC LIMIT 1000,20`。要求排序列为非空整数且覆盖完整唯一键，例如主键 (tenant_id,id)。先取键再按全部键回表，恢复原序；若原计划已证明覆盖且无额外排序，返回 ALREADY_COVERED。不是游标分页。

将第一条例子存为 group.sql，在隔离只读副本上运行。新文件需不存在。公开报告提供原文位置、计划路径、实际检查行及计时；完整候选在私有报告 `_private.candidateSql[0]`。

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare --auto-optimize --auto-shape group2 \
      --sql-file group.sql --isolated-readonly --url jdbc:mysql://localhost:3306/app --user reader \
      --password-stdin --save-json group-private.json --format json

若 digest 中模板 AB 的原例是第一条例子，可以用另一个经授权的租户值作为第二条完整查询。只允许改变指定实值，不插值。私有 replay.json 示例：

    {"version":1,"templates":{"AB":{"sql":"SELECT o.tenant_id,o.state,COUNT(*) AS n,SUM(o.amount) AS total FROM orders o WHERE o.active=1 GROUP BY o.tenant_id,o.state HAVING o.tenant_id=8 AND COUNT(*)>=2"}}}

由目标维护者独立确认两份原始 UTF-8 SQL（包括空白和分号）。在原目标配置的 `samples.AB` 中保留 schema、sha256，增加 secondSha256；不要根据待测文件自行授权。两条任一未通过离线准入则整组不连接，不回退为单条。

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --mode compare --auto-optimize --auto-shape group2 \
      --digest digest.json --top 5 --replay-file replay.json --isolated-readonly --target-profile isolated.json \
      --password-stdin --include-sql --private-report replay-private.json --format json

回放支持 group2、page2、join3、self、outer。按累计耗时最多取前 5 个模板，每组同一只读快照依次比较 S1、S2，各预热 1 对、正式 8 对。每组最多 36 次业务执行、24 秒，全批 180 次、120 秒；辅助 JDBC 请求另列。见 `items[].replay.samples[]` 和 `replayBudget`。只有两条都达标才报 ALL_SAMPLED_GAIN，不设模板赢家；结果不等、明确回退、证据不足和未一致获益分别为 RESULT_MISMATCH、REGRESSION、INCONCLUSIVE、NO_UNIFORM_GAIN。空结果不推荐。覆盖率按完整导入集合统计，不外推生产收益。

**v0.4.0 新形态**：以下两条命令均需显式选择一种形态；不指定仍是 rows。旧的 group、join、semi、page 准入不变。

- `join3`：三个不同表、两条显式 INNER JOIN，改写首表日期等值。
- `self`：同表两个别名的 INNER JOIN，只改写左侧日期等值。
- `outer`：两个不同表的 LEFT 或 RIGHT JOIN，只改写保留侧 WHERE 日期等值，不移动 ON 条件。
- `exists`：单个正向相关 EXISTS，内层 SELECT 1 且只有内外键等值。只对内键分组去重，保留外层重复行。

例如将 `SELECT a.id FROM orders a WHERE EXISTS (SELECT 1 FROM tags b WHERE b.k=a.state)` 存为 exists.sql。仅在隔离只读副本执行，两侧键须为同类型同符号整数。实测可能返回 NO_GAIN，而非强行推荐。

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare --auto-optimize --auto-shape exists --isolated-readonly \
      --sql-file exists.sql --url jdbc:mysql://localhost:3306/app --user reader --password-stdin --save-json exists-private.json
    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --mode compare --auto-optimize --auto-shape exists \
      --digest digest.json --isolated-readonly --target-profile isolated.json --password-stdin --format json \
      --include-sql --private-report batch-private.json

读取 verification.reasonCode 和可选的 detailCode 定位拒绝条件。详见[准入、指标与复现](benchmarks/business-sql/auto-optimize/README.md)、[自动优化验收](benchmarks/business-sql/acceptance/2026-12-12-auto-optimization/README.md)及[未覆盖项](docs/optimization-backlog.md)。不带 --auto-optimize 时沿用下面的原有行为。

## 原有单条分组 YEAR 对照

在隔离的 MySQL 8.0 InnoDB 副本上使用只读账号（采集实测指标还需可读 performance_schema.threads 和 performance_schema.events_statements_history，并启用语句 history 与计时）：

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare --isolated-readonly \
      --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
      --sql-file query.sql --save-json evidence.json

直接输出原 SQL 的慢因与证据、工具生成的完整优化 SQL、前后索引与计划估算、实际检查行数和服务端耗时，以及本次结果是否一致。可选 --format json；--save-json 保存同一次测量的完整计划和逐轮数据，不覆盖旧文件。**compare 实际执行查询**；analyze 仍不执行输入 SELECT。不加自动开关的 compare 支持的形态是单表 SELECT 分组列, COUNT(*) ... WHERE YEAR(日期列)=年份 GROUP BY 同一分组列，不接受任意 SQL 或手填替代 SQL。在线 analyze 新支持这种分组的 COUNT(*)，verify 的执行白名单没有改变。见 [已有 Percona 样本的真库报告](benchmarks/business-sql/public-cases/percona/live-year/README.md)。

### 原有实测报告怎么看

单条 `compare` 的顶层和 `workload --mode compare` 的 `items[].measurement` 都包含 `counterSource`、`counterScope`、`metrics`、`warmupPairs`、`measuredPairs` 和 `pairOrder`。先预热一对，再从优化 SQL 开始，前后交错实测 8 对。指标来自同会话的 `performance_schema.events_statements_history`，按 SQL 文本和递增事件号确认归属：

- `ROWS_EXAMINED`：每条语句实际检查的行数，不是返回行数、计划估算或迭代器行数之和。
- `TIMER_WAIT`：服务端语句耗时，皮秒换算成毫秒，不含客户端网络往返。
- 每侧 `counters` 列出有效样本数、状态和缺失原因。中位数只在该指标所有轮次完整时给出。没有计数读取权限时保留结果比对与普通计划，返回 `COUNTERS_PERMISSION_DENIED`，缺失数值、相应差值和提速比为 null，不用零代替。结果不一致时即使计数齐全也不宣称提速。

## 其他用法

Java 21+, Maven. Build with `./mvnw package`; execute the MySQL 8.0.44
Testcontainers gate with `./mvnw -Pit -Dit.test=AnalyzeIT verify` (requires Docker).
For Colima set DOCKER_HOST to its Unix socket and TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE
to /var/run/docker.sock.

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar analyze \
      --url jdbc:mysql://localhost:3306/app --user reader --password-stdin \
      --sql-file query.sql --format json

Supply one password line on stdin via your credential manager. Default format: text.
Use a SELECT-only account. CLI accepts a plain host/port/database URL, not
credentials or driver options in the URL. Both output formats derive from
the same report. No findings means no matching rules, not proof of optimality.

    var sdk = new advisor.core.MysqlAdvisor();
    var report = sdk.analyze(connection, sql, advisor.core.AnalyzeOptions.DEFAULT);
    String jsonPlan = sdk.explain(connection, sql);

For analyze/explain: ordinary EXPLAIN and metadata reads only. Caller-owned connections remain open;
the SDK never commits, rolls back or changes connection settings. The CLI closes
its own connection. Metadata failures are warnings; EXPLAIN failures are errors.

Offline (no JDBC connection or credentials):

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar inspect --sql-file query.sql --explain-file plan.json --format json

Both modes run five plan rules and three structural checks: YEAR or DATE on a filter
column, a literal LIKE pattern starting with % or _, and LIMIT offsets of
10,000 or more by default. SQL evidence uses half-open UTF-16 offsets into
the supplied SQL. In the current whitelist use explicit ESCAPE (e.g.
LIKE '!%abc' ESCAPE '!') for a literal wildcard; backslash-containing
literals remain unsupported. The offline `inspect` command does not generate candidates.

For SQL alone, the separate SDK call `sdk.inspectIndexHints(sql)` returns
single-column hypotheses. For example, `SELECT * FROM sakila.film f WHERE f.length=?`
yields `sakila.film.length` with the original span of `f.length` and a quoted
ADD INDEX **preview**. Status is always `SCHEMA_UNVERIFIED`: this API takes no
connection, cannot confirm a base table or type, and cannot detect an existing
index. Check the real session object, index definitions, width and selectivity
before treating a hint as actionable. It does not measure cardinality, suggest
dropping an index, or run the DDL. These hints are not included in the existing
`inspect`, `analyze` or `verify` reports.

The offline review handles conjunctive column equalities, the first eligible
range per table instance, qualified join keys and simple grouping/ordering
keys. A preserved outer-join side is not a lookup side merely because it occurs
in ON. Ambiguous, merged or possibly correlated names do not identify a table;
mixed-direction sorts and ordering without a WHERE do not yield separate
ordering hints. UNION arms retain separate scopes; for positive IN subqueries
both operands must identify local sources to suggest membership keys. A
mode-dependent double-quoted operand is not treated as either a known string
literal or a bound column. Explicit `USING(id)` is join-key evidence for
each identifiable lookup operand, not a binding for an unqualified `WHERE id=?`.
No offline columns are inferred for NATURAL JOIN. Parameters are fine for this offline review.

For a write, use `sdk.inspectMutationIndexHints(sql)` instead. It inspects
lookup conditions in supported UPDATE/DELETE statements and the source SELECT
in INSERT/REPLACE (including UNION arms). SET targets and destination column
lists are not lookup keys. For example, `UPDATE orders SET note=? WHERE tenant=?`
yields only `orders.tenant`, with evidence pointing into the original UPDATE.
A supported VALUES-only insert returns an empty list. Forms outside this
whitelist (e.g. a subquery in SET or ON DUPLICATE KEY UPDATE) are rejected,
not reported as “no hint”. Neither the write nor the DDL preview is executed.

For SELECTs outside the ordinary EXPLAIN grammar, the metadata-only SDK call
Signed, decimal and scientific numeric predicates are also recognized by the index-only
review, including numeric IN lists and BETWEEN bounds. The metadata path does not
suggest a string-column lookup based on a numeric comparison.

`reviewQueryIndexes(connection, sql, AnalyzeOptions.DEFAULT)` uses the same
SELECT shapes as offline index hints, but requires bound input and rejects
mode-dependent double quotes. It checks current-session persistent tables,
column types and existing indexes. UNION arms have independent bindings and
share one statement-wide limit of three candidates; no SELECT, plan or DDL
from the caller is executed. Its report contains candidates and warnings,
not a simulated EXPLAIN or proof of index use.
For a positive filter such as `tenant IN (7,NULL)`, only 7 can match.
The index reviewer classifies that as one lookup, treats multiple non-NULL
values as a range, and proposes no key for an all-NULL list alone. This does
not remove NULL from the SQL or generalize the rule to NOT IN.

With a borrowed connection, `sdk.reviewMutationIndexes(connection, sql, AnalyzeOptions.DEFAULT)`
returns an `AnalysisReport` containing metadata-backed index candidates and warnings.
For `UPDATE orders SET note='paid' WHERE tenant=7 AND created>=20240101`
(with integer keys), it can suggest `(tenant, created)` rather than two
independent single-column hints. An existing covering index suppresses it.
It does not send the write or an EXPLAIN to JDBC, read table data, issue DDL,
or change connection state. It uses session-visible source tables, not an
INSERT destination's dictionary; VALUES-only writes need no lookup. A
shadowing temporary table or inaccessible dictionary yields a warning rather
than a schema-free guess. Bound review rejects placeholders and mode-dependent
double quotes before JDBC; use the offline entry point for parameterized SQL.
This is not validation of assignments, destination types or write permissions.

Online analyze also returns up to three heuristic index candidates (up to
three columns each by default), with reasons and validation steps, not DDL.
To render a separate, named ADD INDEX preview, explicitly call
`candidate.previewAddIndex("idx_lookup")`. It preserves key-part order and
per-column prefix lengths. Pass raw names, not SQL-quoted tokens: each component is quoted separately and embedded backticks are doubled. The target is `table` or `schema.table`; dots inside components, control characters and trailing spaces are rejected. This preview performs no
JDBC calls. The caller must verify name availability, the current target
schema and engine limits. It does not issue DDL or propose dropping an index.
For SOAR-style naming, `candidate.suggestedName()` uses `idx_` plus the ordered
column names; `suggestedName("ix_")` overrides the prefix. The preferred name
fits the 64-character limit but can collide after truncation. Pass it to the
connection-aware preview below when you need collision checking. For offline
single-column hints, `hint.previewWithPrefix("ix_")` returns a named preview
without changing its `SCHEMA_UNVERIFIED` status or checking the catalog.
For a schema-qualified candidate, `sdk.previewAddIndex(connection, candidate, "idx_lookup")`
also checks the persistent table in the current session and reads all reported
index names. A case-insensitive collision gets the first unused suffix
(`_2`, `_3`, …) within the 64-character limit. Invisible and functional index
names count too. This does not reserve the name, revalidate the candidate's
columns or apply it; review the current definition before using the preview.
A visible
BTREE index suppresses a candidate if its leftmost parts match in order and
each part is full length or at least as long as the proposed prefix.
For a homogeneous multi-column ORDER, its varying sort columns in that
prefix must also have compatible relative directions (all ASC or all DESC).
A column proved fixed by WHERE does not constrain the scan direction.
Mixed-direction ORDER, expressions, ambiguous owners, or a WHERE term that
cannot contribute a lookup do not extend a candidate with sorting keys;
independent filter candidates and diagnostics are retained. When GROUP BY
and ORDER BY coexist, only GROUP BY contributes a suffix. Online analysis can
still offer a sort-only candidate without a WHERE, unlike the offline hints.
This API does not design mixed-direction indexes or guarantee a filesort disappears.
See the MySQL manual on [ORDER BY optimization](https://dev.mysql.com/doc/refman/8.0/en/order-by-optimization.html)
and [STATISTICS.COLLATION](https://dev.mysql.com/doc/refman/8.0/en/information-schema-statistics-table.html).
A varying leading range outside the ORDER list prevents both otherwise identical
indexes from providing that order; suffix direction alone is then not a reason
to recommend a second index.
For example, a utf8mb4 VARCHAR(255) lookup can produce `label(191)`;
JSON keeps `columns: ["label"]` and `prefixLengths: {"label": 191}` separate.
The optional sixth AnalyzeOptions argument, maxIndexColumns (0–16), limits key parts independently of byte budgets and the three-candidate limit. Use 5 for SOAR’s default width; 0 suppresses proposals and skips dedicated metadata review/sampling after input validation.
The last two arguments of `new AnalyzeOptions(rows, filtered, offset,
maxIndexColumnBytes, maxIndexBytes)` set advisory payload budgets (defaults:
767 bytes per part, 3072 total). These are policy thresholds, **not** detected
engine limits or EXPLAIN key_len. Numeric/temporal parts consume the remaining
budget; shortened strings leave two bytes of headroom. Nonbinary prefixes
count characters, binary prefixes count bytes; TEXT/BLOB require a prefix.
No prefix is suggested solely to satisfy a sort or group. Missing size
metadata is reported as unassessed, not zero; without a known unit no LOB
candidate is produced. Check prefix selectivity, storage engine, row format
and page size before experimenting. See the [MySQL prefix index rules](https://dev.mysql.com/doc/refman/8.0/en/column-indexes.html)
and [InnoDB limits](https://dev.mysql.com/doc/refman/8.0/en/innodb-limits.html).
For each table instance, conjunctive filters contribute equality columns first
(including singleton literal IN and IS NULL on known nullable columns), then at
most the first distinct range column (inequalities, multi-value literal IN,
[NOT] BETWEEN, fixed-prefix LIKE or IS NOT NULL on a known nullable column).
GROUP BY / ORDER BY columns may follow; this is not a promise of sort elimination.
String columns compared to numeric literals do not supply lookup terms.
For ENUM/SET, string equality and all-string IN can supply lookup terms;
lexical ranges, LIKE, ordinal/bitmask comparisons, and joins to a different
field do not. BIT accepts unsigned integer predicates within the SELECT
whitelist, not quoted strings. Packed keys are never shortened: ENUM/SET use
the declared member count and BIT the declared bit count, following [MySQL
storage requirements](https://dev.mysql.com/doc/refman/8.0/en/storage-requirements.html).
Sampling budgets ENUM/SET by the maximum label output in bytes, not packed
key size; an unknown output bound means no probe for that column.
No table scan or cardinality measurement is performed by ordinary analyze.
Use an account with table-level SELECT and visibility of all columns and indexes
on the analyzed tables; incomplete privilege-filtered metadata may not be
distinguishable from a complete result. Offline inspect never suggests indexes.

**Outer joins (JOI.003).** Analyze reports a LEFT/RIGHT JOIN only when a
WHERE predicate of the **same block** rejects that edge's null-extended rows.
The finding locates both the join and the rejecting predicate. For example,
`l LEFT JOIN r USING(id) WHERE r.status='open'` qualifies; a filter on
`l.status`, a merged `id`, or `r.status IS NULL` alone is not proof.
One rejecting conjunct suffices; every disjunct must reject the same optional
side. This is diagnostic only: check the intended treatment of unmatched
rows, not an instruction to move WHERE to ON. MySQL can already perform
[outer join simplification](https://dev.mysql.com/doc/refman/8.0/en/outer-join-simplification.html).

**Fixed GROUP BY / ORDER BY keys.** Analyze can report a bound key fixed by
a conjunctive WHERE equality or singleton IN in the same query block. It
distinguishes table instances even in a self-join; an outer-join ON predicate,
a correlated inner filter, OR, or a multi-value IN is not proof. Supported
domains include integer literals, canonical decimal strings for integer
comparisons with absolute value below 2^53, four-digit YEAR values 1901–2155,
and CHAR/VARCHAR equality in a known column collation. Equal sort keys do
not imply identical stored text. Reports locate the key and predicate; they
do not remove GROUP BY or promise a faster plan.

`sdk.reviewGroupByAliases(connection, sql)` diagnoses grouping by a computed
output name in flat SELECT blocks, including individual UNION operands. All
operands are validated before metadata access. Each resolves its own aliases;
only table definitions are shared across operands. For example, with `items(id INT)`,
`SELECT MOD(id,2) AS parity FROM items GROUP BY parity` reports CLA.010;
changing the alias and group key to `id` does not, because the base column
wins. Both the use and its projection definition have source spans. This
metadata-only call reads each relevant persistent table definition once, never
the statement or a plan. Missing/temporary definitions, ambiguous expressions
and wildcard outputs do not prove alias use. Normal online analyze reuses the
definitions it already reads for its existing supported SELECT subset; offline
review never assumes an unseen column is absent.

**Column comparisons (SOAR ARG.003).** Normal `analyze` checks bound WHERE
and JOIN ON operands using the same column metadata read. For a statement
that may fail EXPLAIN (for example, two incompatible column collations), use
`sdk.reviewComparisons(connection, sql)`. This SDK call issues only SHOW
CREATE TABLE and a parameterized column metadata query per persistent table;
it does not read rows, request plans or suggest rewrites/indexes. A type or
known charset/collation difference is reported with separate source spans for
the two operands. The message does not assert a CAST direction or a lost
index. Missing metadata, ambiguous aliases and merged USING columns are not
proof of a mismatch; inspect report warnings when metadata is unavailable.
UNION operands are bound separately. For the supported UPDATE/DELETE read side
or INSERT/REPLACE SELECT source, use `reviewMutationComparisons(connection, sql)`.
It shares the read-source allowlist of the mutation index review; it does not
compare SET/VALUES assignment types, inspect destination-only tables, or execute DML.

The comparison-only entry accepts signed integers, decimals and exponent
notation, including mixed literal IN and NOT IN lists. A NULL member has
no conversion family and does not hide a mismatch in another member. For instance, in
`label NOT IN ('-1.25', -1.25, 4e2)` on VARCHAR, the finding points to the
second item, not its quoted lookalike. Evidence distinguishes the written
decimal from an approximate exponent literal without rounding its source text
(see [MySQL numeric literals](https://dev.mysql.com/doc/refman/8.0/en/number-literals.html)).
A numeric literal compared with a string column keeps the existing
`IMPLICIT_NUMERIC_COMPARISON` code. A fractional or exponent literal compared
with an integer column is a type-family advisory (`ARG.003`), not proof of
loss of precision. Other diagnosed differences also use `ARG.003`.
The full [SOAR literal family table](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/heuristic.go#L290) is opt-in through this entry: even an exact comparison such as DECIMAL = integer may get an informational finding. Ordinary analyze retains its narrower policy. This does not widen analyze, explain or verify. Quoting or unquoting
literals can change results. See MySQL's [comparison conversion rules](https://dev.mysql.com/doc/refman/8.0/en/type-conversion.html)
and [collation coercibility](https://dev.mysql.com/doc/refman/8.0/en/charset-collation-coercibility.html).

**Opt-in cardinality check on an isolated copy (SDK only).** Supply a factory
for a fresh, non-pooled SELECT-only connection to a stable MySQL 8.0 fixture
(no concurrent DDL); the sampler closes it. This is not a flag on normal
analyze or verify and never runs the input SELECT. UNION branches share the
table/row budgets but not their column bindings. For supported DML, use
`sampleMutationIndexCandidates(factory, sql, options, maxRows, minPercent)`
to sample only the read sources. A VALUES-only write has no read sources and
does not open a connection; a write is never passed to the driver.

    var r = sdk.sampleIndexCandidates(isolatedFactory, sql, AnalyzeOptions.DEFAULT,
                                      1000, 5.0); // max fixture rows/table, minimum distinct %
    // r.samples(): table, column, non-NULL distinct count, visible rows
    // r.uniqueColumns(): proven non-null single-column keys, NOT measured counts
    // r.indexCandidates(), r.warnings()

For eligible filter/join columns, each confirmed local InnoDB table receives
at most one aggregate over a derived SELECT with LIMIT (row budget + 1).
The numerator is [COUNT(DISTINCT column)](https://dev.mysql.com/doc/refman/8.0/en/aggregate-functions.html)
under the column's collation; the denominator is COUNT(*) from the same
statement, including NULL rows. For an empty or oversized table there is
no measured ratio: an arbitrary first N is not a representative sample.
A proven single full-column PRIMARY or NOT NULL UNIQUE key can be ranked
without touching its values. For equality and range roles separately, sort
measured columns by descending distinct percentage (stable ties); unmeasured
columns retain their slot. A measured percentage strictly below the explicit
threshold drops the column; zero disables this filter. GROUP/ORDER terms
are not independently reordered. This is a column-level heuristic, not the
selectivity of a particular predicate, a prefix, or a promise of a faster plan.

Limits: 1–4096 rows/table, 4 distinct source tables per request, 8 measured
columns/table, 2 MiB of declared projected payload/table including the extra
row (not a disk or engine memory guarantee). The sampler does not materialize
TEXT/BLOB. Identity, engine, width, permission or budget limitations are
reported rather than replaced with invented counts. Sampling SELECTs request
a 1 s server execution limit and a 2 s JDBC timeout; a timeout fails the call
without retry, not a hard deadline on connection establishment or driver I/O.
[Why LIMIT prevents derived-table merging](https://dev.mysql.com/doc/refman/8.0/en/derived-table-optimization.html).

**Day filter candidate (implementation pending regression and release acceptance).**
For a single persistent table with a bound DATETIME column, a single WHERE
predicate such as `DATE(o.created_at) = '2024-02-29'` can yield
`(o.created_at >= '2024-02-29' AND o.created_at < '2024-03-01')`.
Only the matched predicate is replaced. Its original UTF-16 span identifies
both the finding and the candidate. Invalid calendar days, an unrepresentable
next day, TIMESTAMP, missing metadata and multiple YEAR/DATE matches do not
produce this candidate. Non-NULL source values must be valid complete dates;
neither a SQL mode nor a plan proves this data precondition.
Offline inspection does not infer a column type. No speedup is asserted.
Future acceptance runs use DateRangeRewriteTest and the DateRangeRewriteIT
scenario called by the existing two-version VerifyReleaseIT. The latter compares
both queries on the same read-only snapshot, including duplicate projected
values and NULL. It writes ordinary EXPLAIN and offline comparison evidence
to the version's release-evidence directory, not a timing measurement.

Online analyze may return a PENDING_VALIDATION YEAR_EQ_TO_RANGE candidate for
one YEAR(date_column) = year predicate in a single-table WHERE. Use a known
DATE/DATETIME column and literal year 1000..9998. No query is replaced or
executed by the advisor. For example (Java SDK, SELECT-only fixture connection):

    String original = "SELECT id FROM orders o WHERE YEAR(o.created_at)=2024 ORDER BY id";
    var report = sdk.analyze(connection, original, advisor.core.AnalyzeOptions.DEFAULT);
    for (var candidate : report.rewriteCandidates()) {
        System.out.println(candidate.preconditions());
        System.out.println(candidate.candidateSql());
        System.out.println(sdk.explain(connection, original));
        System.out.println(sdk.explain(connection, candidate.candidateSql()));
    }

Before adoption, check historical data for incomplete dates, then compare both
result sets (including duplicates and specified order) in one read-only snapshot.
Comparing plans alone does not establish equivalence or improvement.

SDK runtime verification (explicitly executes the SELECT):

    var runtime = sdk.explainAnalyze(
        () -> DriverManager.getConnection(isolatedReadOnlyUrl, reader, password),
        original, VerifyOptions.DEFAULT);

Use a new physical connection on each call, never a pool or an application
connection. Use a SELECT-only account on an isolated replica/test server.
Default query budget: 3000 ms; applies to execution, not opening the connection
or completing driver cleanup. Configure connect/socket timeouts in the driver.
On timeout or interruption the verifier attempts cancellation and discards the
connection; a client error is not confirmation that server work has stopped.

### Explicit runtime CLI
On an isolated SELECT-only test server (not a production primary):

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar verify \
      --sql-file query.sql --url jdbc:mysql://localhost:3306/app --user reader \
      --password-stdin --timeout 3s --format json

Unlike analyze/inspect, verify actually runs the SELECT. Accepted query budgets
are positive whole seconds or milliseconds (e.g. 500ms); default 3s. Reports
go to stdout, errors to stderr. Exit 0: report produced (findings allowed);
2: command-line syntax error; 1: validation, input, connection or execution
failure. Never retry a timed-out query automatically.

Local SDK stages: use sdk.parseExplain(json) to inspect an estimated plan,
or sdk.runRules(new AnalysisInput(sql, plan, AnalyzeOptions.DEFAULT)) to run
offline rules. Run mvn -Pit verify to build the executable JAR and execute the
release matrix. The 8.0.20 image requires linux/amd64 (emulation on ARM).
The release IT writes sanitized SQL, plans, JSON, stderr and exit codes under
target/release-evidence/<server-version>/.

Borrowed connections: metadata-based suggestions require SHOW CREATE TABLE to
resolve the name to a persistent table on that same session. If a temporary
table shadows it, the object is a view, or verification is unavailable, only
that table's suggestions are omitted; SQL and plan findings remain available.

On verify timeout/interruption the caller waits at most 100 ms for the cancel
attempt before independently starting physical abort/close, with another
100 ms cleanup grace. Driver cleanup can continue in the background. This
bounds waiting for cleanup, not server execution or connection setup. The CLI
uses a 5 s JDBC connect timeout; SDK connection settings belong to the factory.

Parameter markers: inspect/analyzeExplain accepts unbound ? markers in supported
expressions for offline diagnosis. Online analyze, explain and verify reject
them before JDBC access; a '?' inside a quoted literal is ordinary data. A
diagnosed YEAR or DATE predicate that cannot produce a candidate gives the reason in
its recommendation or in report warnings. Both > and >= are range predicates
for the same ordered-prefix and metadata checks.

### Compare estimated plans (SDK, offline)
For a caller-confirmed original/candidate pair from the same environment:

    String before = sdk.explain(connection, original);
    String after = sdk.explain(connection, candidate.candidateSql());
    var comparison = sdk.comparePlans(before, after); // also accepts two saved JSON plans

Only a matching single-table operator chain yields field comparisons. Other
supported JSON v1 shapes are shown side by side with reasons and local evidence
paths. Missing fields are not zero or false. This does not verify table identity,
result equivalence or actual speed. No JDBC connection is used by comparePlans. In either comparison mode,
`rows_examined_per_scan` has unit `rows/scan`: this is an estimate per scan,
not a measured or cumulative row count.

For offline advisory review without a captured plan, use
`sdk.reviewSql(sql)`. The first SOAR-aligned checks flag wildcard projections
(COL.001) and SELECT blocks reading a table without WHERE (CLA.001). These
are prompts for review, not instructions to change result semantics. This
entry point accepts a single SELECT, never opens a connection and does not
grant permission to execute the input through analyze or verify.

Offline review also reports implicit/redundant aliases, mixed join syntax,
repeated base tables in a join chain, GROUP BY without ORDER BY, mixed sort
directions, ORDER BY RAND, literal/ordinal grouping or sorting, HAVING,
multi-argument COUNT(DISTINCT ...) and single-table DISTINCT star patterns.
These are contextual checks, not proof of poor performance: e.g. HAVING on an
aggregate must not be mechanically moved into WHERE, and a self-join may be
required. These checks do not change the existing analyze/inspect rule set.

Static mutation review is a separate SDK call with no JDBC argument:

    var findings = sdk.reviewMutationSql("UPDATE items SET label = 'archive'");

It accepts a single INSERT, REPLACE, UPDATE, DELETE or TRUNCATE for advisory
inspection. It checks unfiltered UPDATE/DELETE, UPDATE ordering/limit, missing
target columns, batches above 100 VALUES rows, query-sourced writes, duplicate-key
updates and TRUNCATE. It neither executes the statement nor generates executable
DDL. CREATE TABLE and ALTER TABLE are also reviewed for selected DDL advisories; this method does not accept multi-statement input. An empty result
only means none of these checks matched.

For a separate offline DDL candidate, use
`sdk.mergeAlter("ALTER TABLE t ADD a INT; ALTER TABLE t ADD b DATE;")`.
The offline planner accepts independent ADD/DROP/MODIFY/CHANGE/RENAME column
operations, named secondary index additions/removals/renames, and ADD/DROP
PRIMARY KEY in its supported MySQL grammar. Standalone CREATE [UNIQUE] INDEX
and DROP INDEX are normalized to ALTER clauses, preserving uniqueness, key-part
prefix lengths and directions. Column definitions are copied from the source,
including supported literal defaults and comments. For example:

    String batch = "CREATE UNIQUE INDEX ix ON t (label(6) DESC, id); "
                 + "ALTER TABLE t ADD note VARCHAR(30) DEFAULT 'x;y'";
    var candidate = sdk.mergeAlter(batch);
    // ALTER TABLE t ADD UNIQUE INDEX ix (label(6) DESC, id), ADD note VARCHAR(30) DEFAULT 'x;y';

`mergeAlter` still requires at least two statements and exactly one resolved
spelling of the target (backticks may differ; case and schema are not inferred).
`mergeAlterByTable(batch, true)` explicitly accepts regrouping **independent**
tables; it returns one candidate per target in first-seen order, with source
operations in their original order, including singleton groups. Grouping is
all-or-nothing. Each evidence span points into the **whole input batch**.
The planner refuses conflicting column/index names, dependencies on a changed
column, ambiguous default schemas or case, and unrecognized clauses.
Table renames are refused by default. For a single table, `mergeAlter(batch,
true)` explicitly accepts a name change **only as the final operation**:
e.g. `ALTER TABLE t ADD v INT; ALTER TABLE t RENAME TO next_t`.
Both names must use the same explicit schema or both be unqualified. Case-only
renames, cross-schema moves, subsequent uses and explicit DDL policy settings
are refused. The caller must check destination availability and dependencies. Dropping a column alongside dropping or renaming an existing index
requires schema knowledge and is refused. Explicit LOCK and ALGORITHM settings
must match throughout each table group; they appear once in the output,
never silently weakened. This does not prove the requested algorithm is usable.
Validate on the same schema, data and server version: DDL commit boundaries,
error handling, locks, constraints and rebuild costs can change. Nothing is
executed by these methods; never pass these candidates to verify.

For an unpaged top-level UNION tree, `sdk.rewriteUnionAll(sql, true)`
produces a complete offline candidate only when the caller explicitly accepts
duplicate rows. A false contract, mixed set operations, paging or an already
all-UNION-ALL tree is rejected. Parenthesized set operands are included, but a
UNION inside a leaf SELECT’s scalar subquery or derived table is not rewritten:
accepting duplicates in the final result does not authorize changing a subquery’s
cardinality. The report includes the original operator
locations. No database call or performance claim is made.

To audit existing indexes on one known table (separate from suggesting a new index):

    var overlaps = sdk.reviewExistingIndexes(connection, "app.orders");

Only session-resolved persistent tables are inspected. The method issues SHOW CREATE TABLE
and SHOW INDEX on the caller's connection, releases its own JDBC resources and never
issues DDL. EXACT means identical visible BTREE key parts, prefix lengths and
directions; LEFT_PREFIX means the entire shorter sequence is the start of the
other. PART_PREFIX means only the **last** matched column indexes fewer
characters/bytes (e.g. `label(4)` vs `label(12)`), not that the indexes are
interchangeable. `(label(4),id)` does not match `(label(12),id)`.
The potentially redundant side in `overlaps()` is always nonunique.
Physical overlaps where the shorter side enforces uniqueness, including two
identical UNIQUE keys, are in `constraintOverlaps()` instead.
Unsupported definitions are skipped with warnings. Check workload, foreign keys,
index width and privileges independently; an empty result is not permission to drop anything.

To inspect all **visible base tables of one schema** in bounded pages:

```java
String after = null;
do {
    var page = sdk.reviewSchemaIndexes(connection, "app", after, 16);
    for (var table : page.tables()) { /* inspect overlaps AND per-table warnings */ }
    after = page.nextAfter();
} while (after != null);
```

Use the exact catalog spelling; null schema selects only the connection's
current database, never all schemas. A page size of 1–32 bounds table reviews.
A binary name cursor, with one extra listing row for lookahead, avoids OFFSET,
COUNT(*) and case-insensitive skips. Reuse the same schema and a stable
catalog (no concurrent DDL) across pages; there is no cross-page snapshot.
Listing errors throw, not an empty last page. Views are excluded and even
catalog-listed tables are checked for temporary shadowing on the same session.
No table rows are read and the connection's database is not changed.

Offline `reviewSql` reports ARG.008 for a logical OR in a plain SELECT, even
if no equivalent IN is available. A disjunction across different columns is
not itself a reason to put them in one IN list or evidence of a full scan.

For rewrites, analyze recognizes WHERE and JOIN ON regions of a flat SELECT
that contain only OR-ed equality/positive-IN predicates. The metadata-aware
sequence also handles these regions independently in UNION operands.
Each list groups by the **bound table instance and column**, not the spelling
of the name. A self-join therefore cannot combine the two aliases' columns;
an ON comparison stays on the same join even for an outer join. Constants
and bound column types must agree (integers, or string literals on CHAR/VARCHAR);
`IS NULL`, mixed types and unproved bindings are not converted. For example
`a=1 OR b=9 OR a IN (2,3)` becomes `a IN (1, 2, 3) OR b=9` for integer
columns. Within pure disjunctions the first occurrence determines group order;
each list retains literal spelling, order and repetitions. Never combine terms
across AND. Analyze offers one independent full-query candidate per eligible
region; the OR_TO_IN sequence step applies disjoint, proved regions together.
No timing claim follows from fewer OR branches. See the [MySQL IN comparison
rules](https://dev.mysql.com/doc/refman/8.0/en/comparison-operators.html#operator_in).

To see the read side of a supported DML without executing it, use
`sdk.previewDml("UPDATE orders SET state=2 WHERE id=1")`. Its
`ACCESS_PREVIEW_ONLY` SQL is a SELECT, not an equivalent rewrite of the
write: it does not predict locks, triggers, assignment cost or affected rows.
Single-table UPDATE/DELETE preserve filters, sort and limit; INSERT/REPLACE
expose the source SELECT, including supported UNION chains, parentheses and
global ordering/limits. Only literal VALUES rows (or offline markers/DEFAULT) return a labeled placeholder,
not a plan for writing rows. Flat joined UPDATE and target-list
`DELETE a,b FROM ...` also preserve the original JOIN/WHERE scope; duplicate
join matches are not affected-row counts. Joined assignments must target
visible aliases and use simple literals, parameters or qualified columns.
Both `DELETE targets FROM ...` and `DELETE FROM targets USING ...` accept
plain visible target names. Subquery assignments and joined ORDER/LIMIT are refused. These are offline read previews only.

Offline review distinguishes NULL-containing IN lists from long lists (default
threshold: more than 10 elements), literal LIKE patterns from regex predicates,
and explicit ESCAPE characters from wildcards. It can also flag unordered LIMIT,
UNION deduplication, SYSDATE and nullable COUNT arguments. These findings describe
conditions to inspect, not proof of a scan or permission to change semantics.

To combine offline SELECT rewrites, enable specific rules, for example:

    var seq = sdk.rewriteSelect("SELECT k FROM t WHERE 1=1 HAVING k>?",
        java.util.EnumSet.of(SelectRewriteSequence.Rule.HAVING,
            SelectRewriteSequence.Rule.ALWAYS_TRUE, SelectRewriteSequence.Rule.RM_PARENTHESIS));

The final candidate here is `SELECT k FROM t WHERE k>?`. Each enabled rule
runs once in SOAR registration order, irrespective of the Set's iteration order.
Each step exposes its input SQL and either a candidate (with evidence offsets
into that step's input) or a refusal reason. With no applied rules the final
candidate is empty. Selecting `UNION_ALL_ACCEPT_DUPLICATES` explicitly accepts
a change in row multiplicity; `ORDER_BY_NULL_ACCEPT_UNORDERED` explicitly accepts
unordered groups. Neither is enabled implicitly.

When a rule needs schema, supply a caller-owned connection; e.g.:
```java
var seq = sdk.rewriteSelect(connection, "SELECT id FROM orders HAVING id=1 OR id=2",
    java.util.EnumSet.of(SelectRewriteSequence.Rule.HAVING, SelectRewriteSequence.Rule.OR_TO_IN));
```
If the current session resolves `orders.id` to a persistent integer column,
the result is `SELECT id FROM orders WHERE id IN (1, 2)`. No EXPLAIN or user
SELECT is issued. STAR_TO_COLUMNS, OR_TO_IN, SUB_TO_JOIN, DISTINCT_STAR and
COUNT_STAR reuse their individual schema proofs; without a connection they
record a refusal instead of guessing. With a connection, unbound parameters
are rejected before any request. Only rules explicitly selected are attempted.
Later rules may decline an intermediate SQL shape; no step claims equivalence
or measured benefit. No write, connection-state change or automatic retry.

To combine **single-statement** DML, DDL and SELECT rules, use the same
dispatcher through `rewriteStatement(sql, rules)`, or pass a borrowed
connection as the first argument for metadata-only rules:

```java
import static advisor.core.StatementRewriteSequence.Rule.*;
var r = sdk.rewriteStatement("UPDATE t SET v=3 WHERE 1=1 AND ((k=2))",
        java.util.Set.of(DML_TO_SELECT, ALWAYS_TRUE, RM_PARENTHESIS));
var out = r.outcome().orElseThrow(); // SELECT * FROM t WHERE k=2
// out.status() == ACCESS_PREVIEW_ONLY: not a substitute for UPDATE.
```

Rule order matters: enabling DML_TO_SELECT first converts the write into a
read preview. A later INSERT_COLUMNS or TRUNCATE then has **no write target**
and records a skip. Omit DML_TO_SELECT to generate write candidates instead.
ALWAYS_TRUE and RM_PARENTHESIS can also clean the outer WHERE of a single-table
UPDATE/DELETE directly, without touching SET or ORDER BY, removing the entire
WHERE, or changing a limited write. CREATE TABLE engine, initial sequence,
and legacy integer display width each require their own explicit opt-in.
The final outcome carries all successful stages' preconditions; offsets remain
local to each step. A failed step does not discard previous output. No rule
runs a write, even when a connection is supplied; analyze/verify still accept
only their original SELECT subset. Use `mergeAlter` separately for a batch.

For a saved MySQL TRADITIONAL EXPLAIN, call
`sdk.inspectTraditionalPlan(text)`. Accepts tab-separated batch output, a bordered table or vertical mysql CLI output (\G); rows stay in input order and findings point to
`rows[n]`. Configure access/select types and estimated rows/filtered thresholds
via TraditionalPlan.Options. No JDBC is used and missing fields are not zero.
Use parseExplain for JSON and verify for runtime TREE; these are different formats.
The JSON parser preserves paths through `buffer_result` and the GROUP BY,
ORDER BY, HAVING, optimized-away and UPDATE-value subquery lists, including
each array index. Seeing a table there does not establish that it ran. These
additional operators are not eligible for single-table field pairing.
For a flat table-access view use `sdk.parseExplain(json).tableAccesses()`.
Each row is the original parsed table node with its JSON path, in traversal
order (not measured execution order). Repeated aliases stay separate.
`keyLength()`, `refs()` and `partitions()` retain reported values; a missing
key length is not zero. No TRADITIONAL id, select_type or Extra is invented.
`plan.explainAccessTypes()` explains observed JSON access modes in Chinese;
its Set overload changes highlighting only. Repeated terms list all their node
paths. `plan.reviewTableAccesses(TraditionalPlan.Options.DEFAULT)` separately
screens access types, estimated rows, filtered percentages and absent lookup
references using SOAR's thresholds and first-row exception. A missing reference
is anchored to the reported table name, not a fabricated JSON cell. Neither
call executes SQL or changes the default findings returned by analyze.

For a live tabular plan, `sdk.explainTraditional(connection, sql)` sends only
`EXPLAIN FORMAT=TRADITIONAL` for a validated SELECT. Live and saved plans
share row rules and a Chinese glossary of observed `select_type`, `type` and
`Extra` terms. Repeated terms point to all matching rows; glossary entries
and highlights are not diagnosis hits. Unknown markers remain in the raw row.
For example, `Using index condition` denotes index condition pushdown, not
necessarily a covering index. See [MySQL EXPLAIN output](https://dev.mysql.com/doc/refman/8.0/en/explain-output.html).

To opt in to extra session data:

```java
var result = sdk.explainTraditional(connection, sql, TraditionalPlan.Options.DEFAULT,
        new TraditionalPlan.Capture(true, true, 9999)); // warnings, cost, strict cost threshold
```

Use this connection exclusively for the duration of the call. Warnings are
read first, then session status, with no changes to autocommit, isolation or
read-only settings. Warning messages may contain expanded SQL and sensitive
literals: both supplements are off by default. As in the pinned SOAR reader,
code 1681 is not retained. A successful warning read with no retained rows is
`[]`; a failed read is `null` with its field in `session.unavailable`. A failed
EXPLAIN is an error, not a reason to read stale session data. A session
[Last_query_cost](https://dev.mysql.com/doc/refman/8.0/en/server-status-variables.html#statvar_Last_query_cost)
is an optimizer estimate, not elapsed time or evidence for a particular node.
A returned zero is distinct from an unavailable cost. No query results are
fetched and no EXPLAIN ANALYZE is issued by this method.

For offline CREATE TABLE review, `sdk.rewriteCreateEngine(sql, true)` adds or
replaces the engine with InnoDB; `sdk.resetCreateAutoIncrement(sql, true)`
changes an explicit sequence start to 1. Pass true only after checking engine
compatibility or identifier allocation requirements respectively. Neither API
executes DDL. They return complete pending-validation SQL with original-source
evidence and reject unsupported options, ambiguous edits, and no-op requests.

For a SELECT over base tables (including each operand of UNION / UNION ALL), `sdk.expandSelectStar(connection, sql)`
expands `alias.*`, `table.*`, and explicit `schema.table.*` at their original
projection positions. A leading bare `*` is also supported for one table and
flat joins (including `USING` and `NATURAL`). Repeated projections and
duplicate output labels are retained. For example, `SELECT r.*, l.id FROM
lhs l LEFT JOIN rhs r USING(id)` expands **only** the visible columns of
`r`; the physical table name does not remain visible under an alias.

Each UNION operand binds aliases independently, including when the same alias names different tables in different operands. The expanded widths must agree; otherwise no candidate is returned. The method validates all star owners before any JDBC request. Each targeted
physical table is checked once in the borrowed session. For a bare star
over a merging join, one generated zero-row join obtains the actual order,
labels and source of each visible column. Synthetic aliases distinguish
self-join sides; only identifiers and join shape are used, never application
predicates or values. Qualified stars still read their own table projection. It never executes the supplied SQL or
candidate, changes connection settings, or closes the connection. Re-generate
after schema or privilege changes. Derived tables, scalar subqueries, ambiguous owners or driver metadata that
does not identify a unique origin are refused. The [merged projection is not
the concatenation of both table projections](https://dev.mysql.com/doc/refman/8.0/en/join.html).
This metadata-only grammar does not extend the online analyze/explain/verify
allowlist.

`sdk.rewriteUnorderedGroups(sql, true)` produces an offline ORDER BY NULL
candidate for grouped query blocks without an explicit order. The flag means
that group output order does not matter to the caller. Existing ORDER BY clauses
stay in place. In a UNION, an unparenthesized grouped arm is wrapped before
adding its local ORDER BY NULL; a set-level ORDER BY stays on the set. Pagination,
locking clauses and non-UNION set operations are not supported. This is not a
claim that adding the clause reduces sorting on a given MySQL version.

`sdk.removeDmlOrderBy(sql, true)` returns a pending, offline UPDATE/DELETE
candidate after removing an outer ORDER BY on a single target without LIMIT.
Sort keys may be direct columns or column IS [NOT] NULL (explicit NULL placement). The caller must establish that write order does not matter
(e.g., for unique constraints or triggers). Orders inside subqueries are
preserved. The method does not execute either statement.

`sdk.nameInsertColumns(borrowedConnection, sql)` uses the same read-only
visible-column lookup for INSERT INTO and REPLACE INTO with no target column
list. Each literal VALUES row, or the explicit projection of a supported
SELECT source, must match the visible target width. Source stars, unbound
parameters and trailing write modifiers are rejected. Only the target's
metadata is read; the source SELECT, original write and candidate are never executed.

To opt into reading source metadata, use
`sdk.nameInsertColumnsFromProjection(connection, sql)`. For example, with
`INSERT INTO archive SELECT s.* FROM live AS s` it obtains ordered visible
columns from the two persistent tables, checks equal width, and inserts **only**
the target list. It never runs the source query. For a bare star in a
USING/NATURAL join it uses the merged projection, not the sum of the table
widths. The default method and automatic INSERT_COLUMNS step remain target-only.

To expand the **source SQL itself**, explicitly enable STAR_TO_COLUMNS in
`rewriteStatement` on an INSERT/REPLACE SELECT. Only the source wildcard
spans change; existing target lists are retained and their width is checked.
When also enabled, INSERT_COLUMNS runs afterwards on the explicit projection
and names a missing target list. For example, `INSERT INTO dst SELECT s.* FROM
src AS s` can yield the full explicit target and source lists in two steps.
The steps read table metadata but never run the write or source SELECT.

For a short, otherwise supported INSERT/REPLACE, use
`sdk.previewInsertPrefix(connection, sql, List.of("film_id", "title"))`
**only when the caller knows those are the intended columns**. The source
width must match that list, and those names in that order must match a strict
prefix of the current target's visible columns. The result is labeled
`WRITE_REPAIR_PREVIEW_ONLY`: the original could fail for wrong arity,
whereas the candidate may write data. Inspect omitted columns, defaults,
constraints, generated values and triggers; REPLACE can reset an existing
row. The normal `INSERT_COLUMNS` rule never opts into this repair, and neither
API executes a write.

`sdk.rewriteCountStar(borrowedConnection, sql)` handles one or more direct
COUNT(column) projections on a persistent table, or qualified COUNT(alias.column)
projections on flat joins or in individual UNION operands. On an outer join,
only a column from a preserved table instance can be replaced. Counts from
null-extended sides stay as written, even if their physical column is NOT NULL.
Qualification, including `COUNT(schema.table.id)`, must match the visible owner. A zero-row
column lookup proves nullability: only proven NOT NULL arguments become
`*`; a nullable column or an existing COUNT(*) stays as written. Existing
aliases stay in place. For matching unnamed counts, one additional zero-row probe per source binding
obtains the server's original labels (including case, spacing and
duplicates); the candidate makes these labels explicit. The probe uses only
the validated aggregate projections and table binding, never application
filters. DISTINCT aggregates, full joins and ambiguous owners are not covered. Neither
the original query nor the candidate is executed; no speedup is implied.

`sdk.removeDistinctStar(borrowedConnection, sql)` returns a candidate for a
single-table SELECT DISTINCT with no LIMIT and a visible wildcard (including a
qualified `alias.*`, alone or with direct columns), only when the wildcard output
contains every part of an InnoDB primary key or a UNIQUE key on explicitly
NOT NULL integer, DATE, DATETIME or fixed-point DECIMAL/NUMERIC columns. Each
part of a composite unique key needs this proof. It checks the session's CREATE definition and the
actual zero-row projection; it cannot use a hidden key component. A nullable
unique key alone cannot justify removing DISTINCT (multiple NULL rows can
otherwise collapse). Unknown engines or missing metadata are not proof.
With both STAR_TO_COLUMNS and DISTINCT_STAR enabled, the first step preserves
DISTINCT while expanding the wildcard. The second can remove DISTINCT from
the explicit qualified projection only after rechecking that it covers **all**
current visible columns and a complete key. It does not infer that an
arbitrary explicit column list is unique.

`sdk.pushHaving(sql)` moves a row-level HAVING filter to WHERE in a
single-table non-aggregate SELECT. Both predicates are parenthesized when a
WHERE already exists. Only directly projected, unaliased columns are accepted;
symmetric comparisons, simple IN/BETWEEN and NULL tests can move without
inferring a type. The offline overload does not guess column types for grouped queries.

For grouped queries, `sdk.pushHaving(connection, sql)` and the borrowed-connection
`HAVING` sequence rule read column metadata only. For example, in
`SELECT v, COUNT(*) AS n FROM t GROUP BY v HAVING v>=2 AND n>1`, an integer
`v` allows `WHERE (v>=2) GROUP BY v HAVING n>1`. Direct group-key NULL
checks, same-domain scalar comparisons, literal `[NOT] BETWEEN` ranges and
homogeneous literal `IN` / `NOT IN` predicates can also move;
NULL list members, duplicates and the original spelling are preserved.
Direct COUNT(column), and SUM/AVG/MIN/MAX of exact numeric inputs, may remain
in the SELECT or HAVING; no aggregate predicate is moved to WHERE. MIN/MAX
on exact text domains can also remain. Floating-point accumulation is not
assumed independent of row visitation order. Integer keys require integer literals. For strings the strict rule accepts
BINARY/VARBINARY or CHAR/VARCHAR with `utf8mb4_0900_bin`. It does not assume
that case-insensitive or PAD SPACE groups have a unique displayed value. Every
group key must have a supported exact domain or be constrained to NULL by a
top-level conjunct. A mixed aggregate/key OR stays intact. Text-to-number
comparisons, shadowing temporary tables, alias collisions, ROLLUP, pagination
and unbound parameters do not justify a grouped rewrite. The candidate is
not executed, and no runtime improvement is implied.

`sdk.previewTruncate(sql, true)` offers a **non-equivalent DDL alternative**
for a bare single-table DELETE FROM only. It preserves the qualified target
and never connects or executes. The flag is necessary because implicit commit,
rollback, DELETE triggers, and auto-increment behavior differ; privileges,
foreign keys and application expectations must be checked separately.

The two offline predicate rules below also operate on each UNION operand.
They edit a predicate in its own WHERE or JOIN ON; neither moves an ON
condition into WHERE, and a constant join condition is never deleted.

`sdk.removePredicateParentheses(sql)` removes redundant boolean grouping in
the outer WHERE while preserving AND/OR precedence, literal text and parameter
order. It does not simplify arithmetic, IN lists or function argument lists.
This is an offline readability rewrite, not evidence of a faster plan.

`sdk.removeTrueFilters(sql)` simplifies the outer WHERE using [MySQL's
three-valued AND/OR semantics](https://dev.mysql.com/doc/refman/8.0/en/logical-operators.html).
For instance, `0 OR col=?` keeps `col=?`; `1=1 OR 2=3` drops the
entire SELECT filter, **not** just its true branch. An entirely constant
false or unknown compound becomes `0` or `NULL`. Exact integers, Boolean
literals and equality/inequality of identical plain strings are proofs;
mixed-type conversions and collation-dependent comparisons are not.
The rule never discards a column, parameter, function or subquery because
the other operand is absorbing. Write rewrites still cannot remove the
entire WHERE. Evidence spans refer to the original statement.

`sdk.normalizeIntegerWidths(sql, true)` is an opt-in legacy DDL formatting
rule. It preserves bare INT and INT(10/11), normalizes other explicit INT
widths to 10 and BIGINT widths to 20. It rejects ZEROFILL definitions.
Use only for a target that supports and requires display widths; no table is
modified and the candidate does not reduce integer storage.

The membership rewriter also accepts an EXISTS or NOT EXISTS conjunct with
one or more AND-connected equalities between qualified inner and outer keys.
The comparison domain must match independently for every pair. Only a direct
inner column or integer literal is accepted as its projection. Additional
inner-only filters stay inside the membership test. Positive EXISTS preserves
multiplicity by grouping the complete inner key tuple unless it contains a
whole unique key (index order does not matter for this proof); NOT EXISTS
uses LEFT JOIN with the local filter in ON and tests the inner key for NULL.
Unlike NOT IN, an outer NULL survives NOT EXISTS with ordinary equality.
Correlations under OR, repeated inner key columns and non-equality correlations are refused.

`sdk.joinMembership(borrowedConnection, sql)` can turn a positive, top-level
IN subquery (including one AND term) into an INNER JOIN when both operands
are integers, or have matching DATE, DATETIME or fixed-point declarations,
and the inner table is a confirmed InnoDB base table. String collations,
floating-point keys, TIMESTAMP and cross-family coercions are not inferred. A complete
single-column PRIMARY or UNIQUE key permits a direct join. Otherwise the
candidate filters the inner rows first and groups by the matching key before
joining, so repeated inner keys never multiply outer rows. It does not apply
DISTINCT to the outer projection; repeated outer results stay repeated. A nullable UNIQUE key is sufficient here:
NULL never matches the join equality, and FALSE and UNKNOWN both drop the row
at this positive WHERE position.

One base table per query block is supported. A sole outer wildcard is rendered
as `outer_table.*` to keep the inner columns out of the result. Direct projected columns,
simple local comparisons to literals (including AND/OR), and column ordering
are retained. Unqualified names must resolve to the local table; ORDER BY
output names resolve to their source columns before introducing the join.
For example, `SELECT id FROM orders WHERE region IN (SELECT code FROM regions
WHERE enabled=1)` can generate a join on `orders.region = regions.code`
with `WHERE regions.enabled = 1` if the metadata proves the preconditions.
Row-valued membership is supported when the outer column tuple and the
inner projection have the same width and every corresponding pair has a
proven compatible domain. For tuple NOT IN, NULL in one component does
not veto every outer row: a definitely unequal component makes that inner
row irrelevant. Empty inner results preserve all outer rows for NOT IN.
No row constructors are added to the online execution whitelist.

For a top-level `NOT IN`, the candidate uses a LEFT JOIN. If both keys are
proven NOT NULL, only unmatched rows pass. Otherwise the join also matches
comparisons that would yield UNKNOWN, and an explicit non-null match marker
distinguishes them from an empty inner result. This preserves, in particular,
a NULL outer key with an empty inner set. The null-aware alternative may cost
more; compare plans before adopting it. Membership inside OR,
correlated/unknown columns, ambiguous output names, parameters and inner
LIMIT are not rewritten. The API reads current
session table definitions, never table rows, and does not execute the candidate
or infer a speedup.

Offline DDL review also checks table comments, explicit engine and charset
choices, initial auto-increment values, DUAL table names and view definitions.
The table-option checks apply to fully recognized CREATE options only; omitted
charset is not treated as a mismatch. These findings neither execute DDL nor
prove that the table design is slow.

Column-definition review flags more than two declared TEXT/BLOB columns in a
CREATE, column-level charset/collation overrides, direct string defaults on
large objects, explicit atypical integer display widths, BOOLEAN declarations
and numeric precision choices. DECIMAL is an exact type: its advice concerns
precision/scale, not floating-point rounding. No DDL is executed or rewritten.

Offline SELECT review also checks excessive table counts within a query
block, explicit cross-schema joins, DISTINCT over joins, repeated DISTINCT
use, LIMIT directly inside a positive IN subquery, and use of != rather
than <>. These are diagnostics, not automatic rewrites or speed estimates.

WHERE review reports the source of constant integer conditions, reversed
integer BETWEEN bounds, chained equalities, and a column directly used in
a function or arithmetic operation on the left of a comparison. A finding in
an OR branch is not a verdict about the entire filter. The integer truth test
is shared with the optional constant-filter rewrite. String findings are **diagnostic only**:
plain single-quoted ASCII words such as `'a'` convert to zero in a boolean
context (conversion can warn); identical single-quoted strings can be compared
without assuming a collation. Other spellings, escapes, and parameters are not
assumed equivalent. Double quotes around an expression with boundary spaces
prompt a mode check, not a trim: under ANSI_QUOTES they delimit identifiers.
Numeric literal evidence in column comparisons and INSERT VALUES distinguishes
exact decimals (0.00001) from approximate scientific notation (1e-5) without
assuming the destination column type.

DDL review also checks explicit foreign keys, more than ten declared
table-level indexes, keys wider than five columns, new uniqueness constraints
on existing tables, FULLTEXT indexes and idx_/uk_ naming. These checks use
DDL definitions, not live row counts, and do not remove indexes or scan for
duplicate values.

For a parsed, explicit CREATE TABLE definition, primary-key review distinguishes
no declared row key, a composite key, a nonstandard type/signedness and an
integer primary key whose values are not auto-assigned. A UNIQUE key avoids
the missing-row-key diagnostic but does not imply that an online migration
will succeed. CREATE TABLE LIKE/AS and executable comments are not used as
proof of key absence. Application-assigned identifiers can be intentional.

Within a CREATE TABLE column/constraint list, mutation review recognizes both
UNIQUE KEY and UNIQUE INDEX. The compatibility path is limited to table-level
constraint tokens and preserves original evidence offsets. It is not used for
query execution, rewrite rendering, or JDBC input validation.

Mutation review distinguishes joined writes from ordinary IN subqueries and
flags an AND at the root of an UPDATE assignment (possibly a mistaken comma).
DELETE, TRUNCATE and DROP also carry a recovery-planning reminder. These
findings neither execute a write nor create or verify any backup.

SELECT review recognizes explicit index/join/cache hints and
SQL_CALC_FOUND_ROWS. It flags a directly projected SUM(column) whose result
can be NULL and grouping/ordering across explicitly qualified table instances
in the same query block. None of these findings establishes that a filesort
occurred or that removing a hint would improve execution.

With verified integer column metadata, analysis can identify a GROUP BY or ORDER
BY key fixed by a conjunctive literal equality in a single-table WHERE. The
finding points to both the key and its predicate. It does not remove GROUP BY
(which can change empty-input aggregation), guess projection-alias bindings,
or treat an outer-join ON equality as a row filter.

`sdk.reviewUpdateKey(connection, sql)` checks the assignment targets of a
single-table or flat joined UPDATE against the current session's persistent table definitions.
Qualified SET targets bind to the named table instance; an unqualified name must occur
on exactly one instance. A self-join shares one metadata read, not one namespace. It
issues SHOW CREATE TABLE only. Reading a primary key on the right of SET or
in WHERE does not count as assigning it. Missing metadata or a temporary
shadow refuses the review; an empty finding list is not used for those cases.

`sdk.reviewAlterLobCount(connection, sql)` projects the number of TEXT/BLOB
columns after a proposed single-table ALTER and flags counts greater than two
(COL.007). It reads SHOW CREATE TABLE on the borrowed connection and **does
not execute the ALTER**. For example, if `t` already has two TEXT columns,
`ALTER TABLE t ADD COLUMN payload BLOB` returns a finding with count 3 and
the original table-name span. Independent ADD/MODIFY clauses with simple
integer, date/time, VARCHAR(n) or TEXT/BLOB types and DROP COLUMN are supported. A
temporary shadow, unavailable definition, conflicting column, or unsupported
clause rejects the whole review rather than returning “no findings”. This is
a column-count projection, not a check that MySQL would accept the DDL.

The offline `reviewMutationSql(sql)` distinguishes changing a table's
default charset/collation from actually converting its character columns
(`CONVERT TO CHARACTER SET`). Column-level charset declarations do not
trigger this table-level warning. It also flags dropping a foreign key in
a standalone or multi-clause ALTER. Neither rule generates or executes DDL.

Both offline review entries recognize simple chained equalities in WHERE, e.g.
`a=b='abc'` (RES.009). Comparison equality is left-associative, not a test that
all three operands are identical; see [MySQL operator precedence](https://dev.mysql.com/doc/refman/8.0/en/operator-precedence.html).
The review retains original source spans, does not mistake UPDATE assignments
for comparisons, and does not emit a rewrite or change online SQL admission.

For DDL review, `reviewMutationSql(sql, maxFingerprintBytes, allowedCollations)`
accepts a case-insensitive collation allowlist. The default is empty: explicitly
setting a table/database collation prompts review (TBL.008), not a claim that
the collation is invalid. Omitted settings do not infer server defaults. Simple
CREATE DATABASE/SCHEMA character options are supported, including version-guarded
dump **options only**; a finding inside such an option states the version guard.
No comment is executed. ALTER TABLE also checks explicit charset/engine choices
and named ADD KEY / ADD UNIQUE KEY prefixes.

For per-team DDL policy, use the offline overload below. A custom policy does
not grant permission to rewrite, change engines, or execute DDL.

```java
var policy = new DdlReviewPolicy(Set.of("utf8mb4"), Set.of("utf8mb4_bin"),
        Set.of("innodb"), Set.of("float", "double"), "ix_", "uq_");
var findings = sdk.reviewMutationSql(sql, policy, ReviewLimits.DEFAULT);
```

List entries are case-insensitive; index prefixes are case-sensitive and the
empty prefix permits any name. An empty engine set permits any *explicit*
engine; a missing CREATE TABLE engine is still reported. Empty charset and
collation sets approve no explicit settings; an empty discouraged-type set
disables COL.018. The type policy inspects declarations, not words in comments.


`reviewSql` and `reviewMutationSql` identify actual subqueries (SUB.001)
and function calls inside them (SUB.006), with original SQL spans. SUB.004
uses SOAR's default score: start at one, add one per subquery, warn when
the score exceeds five. Five independent scalar subqueries therefore trigger
it even though none is nested in another. CTE definitions, parentheses on
UNION branches and redundant parentheses do not themselves increase the
count. None of these findings implies a correlated execution or recommends
replacing a subquery with a JOIN without checking the plan and row semantics.

Offline expression review also checks filtered COUNT in its own SELECT block
(FUN.002), the mode-dependent double-pipe operator (FUN.003), and unquoted
date-shaped subtraction such as `WHERE d < 2018-01-10` (LIT.002). LIT.001
flags an IPv4-shaped prefix in quoted text, not a verified address or proof
of a storage type. LIT.003 asks about a possible list of IDs for text-typed
ID columns and REGEXP/RLIKE on ID columns; scalar string IDs remain valid.
These are diagnostics, not automatic SQL/schema changes. For double pipes
see the [MySQL SQL mode reference](https://dev.mysql.com/doc/refman/8.0/en/sql-mode.html#sqlmode_pipes_as_concat).

For compound keys (KEY.004), review checks the declared parts of each
individual index/constraint, including anonymous MySQL table-level indexes.
It does not combine independent indexes or reorder key parts. SOAR JOI.006
uses the same subquery-presence test as SUB.001; one SUB.001 finding covers
both, without recommending an unconditional JOIN rewrite.

RES.001 flags an uncovered projection in a grouped query block. For example,
`SELECT region, rep, SUM(amount) FROM sales GROUP BY region` points to
`rep`, not to the argument of SUM. This is a request to check whether each
group determines one representative, not a recommendation to add `rep` to
GROUP BY: doing so could change the number of rows. The review does not
infer uniqueness from an unknown schema. See
[MySQL's GROUP BY rules](https://dev.mysql.com/doc/refman/8.0/en/group-by-handling.html).

TBL.001 flags an explicit partition layout in supported CREATE TABLE and
ALTER TABLE definitions and suggests checking pruning with the actual
predicates. Dropping or truncating an existing partition is not the same
event. The RANGE compatibility path validates both the CREATE prefix and
the full partition definition offline; no synthetic ALTER is sent to MySQL.

**Offline naming and NULL review.** Both SDK review paths locate the original
tokens for non-ASCII identifiers (KWR.004), identifier style (STA.004),
whitespace after a qualifier dot (STA.002), and explicit NULL (COL.011).
For example, `SELECT '列' AS c` does not flag an identifier; using 列 as the
alias does. These findings are not performance measurements.

DDL review also checks declared table/column names against the pinned
SOAR keyword and English singularization dictionaries (KWR.002/KWR.003);
this is not the current server's reserved-word list. SEC.002 flags text or
binary columns whose own name mentions password/pwd for review, without
reading stored credentials or asserting that they are plaintext. Its finding
does not include the column default.

The keyword and inflection data are vendored as a small offline resource.
Run `python3 benchmarks/business-sql/audit_soar_names.py ARCHIVE` to verify
the snapshot against the pinned SOAR source archive without unpacking it.
Upstream license and notice files ship under `META-INF/third-party/`.

`reviewMutationSql` also recognizes single MySQL `CREATE TRIGGER`,
`CREATE PROCEDURE`, and `CREATE FUNCTION` declarations offline (FUN.007–009).
Evidence covers only the declared name, not the definer or body. A finding
identifies a declaration header, not a server-valid routine: procedure and
function headers alone are sufficient. Simple bodies and bounded, unlabeled
`BEGIN ... END` bodies are accepted; client `DELIMITER` scripts, executable
comments and trailing statements are not supported. No JDBC, body analysis,
or rewrite is performed.

For SOAR LIT.004, call `reviewClientDelimiter(text)` on raw client text starting
with `USE` or `SHOW DATABASES`. The default terminator is `;`; a second argument
sets a literal terminator. Trailing whitespace is not removed before checking
the suffix. The finding locates the command keywords only. This is a text lint,
not script parsing or a relaxation of the online SQL guard.

For file transfers (SOAR RES.008), use `reviewMutationSql` for
[`LOAD DATA [LOCAL] INFILE`](https://dev.mysql.com/doc/refman/8.0/en/load-data.html)
and `reviewSql` for
[`SELECT ... INTO OUTFILE/DUMPFILE`](https://dev.mysql.com/doc/refman/8.0/en/select-into.html).
Either returns a file-operation finding whose evidence is the keyword alone;
it does not read a file, return its path, execute SQL, or propose a rewrite.
`SELECT ... INTO @x, @y` retains ordinary query diagnostics without this
finding. This is a single-statement, offline subset, not server-side syntax
validation: filenames and format strings must use single quotes, and nested
file destinations, executable comments and scripts are not supported.

### Per-call review thresholds

Pass immutable overrides to the offline SDK without changing defaults for another
request. Each rule fires strictly **above** the limit; zero is a real limit, not
a switch to disable the rule. This does not change CLI, analyze or verify policy.

```java
var limits = new ReviewLimits(Map.of(ReviewLimits.Limit.IN_ITEMS, 20,
                                    ReviewLimits.Limit.VALUES_ROWS, 250));
sdk.reviewSql(sql, limits);         // SELECT
sdk.reviewMutationSql(sql, limits); // separate offline DML/DDL entry
```

Defaults: 2048 normalized fingerprint bytes, 10 IN items, 100 VALUES rows,
5 key parts (including referenced foreign-key lists), 10 table-level index or
constraint declarations (not physical indexes), 40 table columns, 2 TEXT/BLOB
columns, 5 distinct table names, 5 DISTINCT uses, 5 root-plus-subquery nodes,
and 1024 VARCHAR characters. JOI.005 counts unqualified source-table names
across a statement (including subqueries) once and skips a top-level UNION,
as in the pinned SOAR callback. This is not a join-depth limit.
`reviewAlterLobCount(connection, sql, limits)` uses the same LOB threshold;
only the metadata read touches JDBC. The IN-list rules for NULL and length
inspect the same parsed expression in SELECT, UPDATE, DELETE and INSERT/REPLACE
sources, including JOIN conditions. IN subqueries are not counted as lists,
and a CHECK constraint is not a query filter.

### Fingerprint length (SOAR CLA.012)

`reviewSql(sql)` and `reviewMutationSql(sql)` warn when the **normalized**
length exceeds 2048 bytes, not when the original SQL is long. Use
`reviewSql(sql, maxFingerprintBytes)` or the corresponding mutation overload
to set the limit; equality does not warn. For example, a long string literal
in a simple predicate counts as one placeholder. A finding reports a numeric
byte count, not the SQL or the normalized text.

The built-in counter handles a subset of validated SQL (including simple
projections, joins, comparisons, and bounded IN/VALUES lists). It deliberately
does **not** substitute raw length for unknown legacy normalization behavior
such as comments, arithmetic, NULL, explicit ASC, or compact `IN(1)`. An
absent finding therefore does not prove that every SQL shape was evaluated.

If your collector supplies the actual **Percona fingerprint text**, call
`reviewPerconaFingerprint(fingerprint, maxBytes)` instead: it counts UTF-8
bytes without normalizing a second time. Its evidence path refers to the
fingerprint input, not a span of original SQL. Do not pass a hash, a MySQL
performance_schema digest, an unidentified template, or raw SQL here. No
Go runtime, additional CLI, database, or network access is required by the SDK.

For the optional SOAR-style covered-index removal preview, call
`previewDropCoveredIndex(connection, "db.orders", "ix_a", "ix_ab", true)`
**after** the covering index exists. The flag confirms that the caller has
reviewed foreign keys, index hints, workload and DDL effects; the SDK does not
check those dependencies. This reads the current session's table definition
and indexes, and returns DDL text only for an ordinary index that is a strict
left prefix of the named visible BTREE. Use the catalog spelling of both names.
A proposed ADD, a unique key to remove, a shadowing temporary table or an
unconfirmed cover does not qualify. Normal reports do not emit DROP statements.

<a id="workload-profile"></a>

### 从 pt-query-digest 报告开始（离线）

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --digest digest.json --top 10 --format json

接受按 fingerprint 分组的单份 JSON / JSON-anon（[3.7.0 实物夹具](src/test/resources/workload/README.md)）。
按导入模板累计秒数降序，不按代表样本耗时排序；报告全局分母缺失或小于导入总量时改用导入分母。
逐条输出审核结果、证据位置和阶段状态；默认不回显代表 SQL、不连接数据库。离线排名不是全库排名，
静态诊断也不是实测慢因。在线模式有单独的授权步骤：

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar workload --digest digest.json --mode compare \
      --target-profile isolated.json --isolated-readonly --password-stdin --format json

目标配置独立于聚合报告，由操作者核实隔离副本、只读账号及单一来源库。示意（哈希占位符须替换）：

    {"url":"jdbc:mysql://localhost:3306/clone","user":"reader","sourceSchema":"app",
     "samples":{"AB":{"schema":"app","sha256":"<64位小写十六进制>"}}}

哈希对象为独立来源确认的**完整代表 SQL** 的 UTF-8 字节，须与 example.query 完全一致（不自动去空白或添加分号）；不能直接从可能已截断的报告计算然后批准自己。不在名册、来源不明、未绑定、多语句或显式跨库目标均不执行。账号须有直接 SELECT 权限，SHOW GRANTS 若包含未认可权限或活动角色则拒绝。数据库连接只取目标配置，不接受报告附带的命令。--mode analyze 不运行输入 SELECT；对允许的 UPDATE、ALTER 及 CREATE TABLE … LIKE 只读取相应持久表定义，不提交写语句。--mode compare 只运行已有的只读分组 YEAR 白名单，整批 120 秒，到期停止后续连接。需要逐次计数时还须允许读 performance_schema.threads、events_statements_history 并由管理员预先启用相应 consumer；缺失实测不填零。

仅在 `analyze --soar-index-advice` 的字典审核中，样本证明的来源库、URL 库和连接实测库名完全一致时，允许该库名显式限定的读表。对于双引号值，可在对应的 `samples.AB` 中另给 `"doubleQuotes":"STRING_LITERAL"`，前提是独立确认**采集样本的来源会话**没有启用 ANSI_QUOTES；不能用目标库默认模式反推。未知时省略，确认为标识符时可记为 `IDENTIFIER`。此路径仅接受无需处理转义的简单字符串，不执行、EXPLAIN 或抽样；不影响 compare 的准入。

默认展示脱敏候选；需要完整 SQL 和完整计划时同时指定 --include-sql --private-report /path/to/new-report.json。本地文件创建权限 0600，不覆盖既有文件；stdout 仍脱敏。退出 0 可包含明确说明的未覆盖项，退出 1 表示运行故障或结果不一致，2 表示输入/参数无效。固定类型覆盖与数据范围见[逐项矩阵](benchmarks/business-sql/soar-type-matrix.csv)。双版本验收范围和已知差异见[逐项验收报告](benchmarks/business-sql/acceptance/2026-12-12-registry/README.md)。

**固定版 SOAR 规则过滤（可选）：** 在 workload 命令加 `--soar-rule-policy` 可按固定提交 c12ae96 的默认忽略项与冲突顺序过滤诊断；可在 `--soar-config` JSON 中用 `{"ignore-rules":["COL.011","KEY.*"]}` 替换默认忽略项；命令行 `--soar-ignore-rules` 优先。完成静态审核且无可见发现时，`fixedNoFindingDisplay` 单独标明固定版显示的 `OK` 或 `OMITTED`，两者都不计入发现数；跳过审核不显示 OK。JSON 的 `suppressedFindings` 保留每个被隐藏发现及原因，不改变耗时排名，也不等于启用全部 SOAR 功能。见[实现与兼容性清单](benchmarks/business-sql/parity/README.md)。

**DDL 诊断定位：** 同一条 CREATE TABLE 或 ALTER TABLE 可能有多列命中同一规则。请按 `locations` 的原文区间区分，不要只按规则编号去重。能与 AST 对齐时指向列名或键定义；无法确认时保留表级证据。见[固定版 SOAR 对照与双版本验收](benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/README.md)。

**客户端终止符只审核：** `workload --digest digest.json --client-delimiter // --format json` 检查代表样本中原始 USE/SHOW DATABASES 文本的结尾。无须启用改写，不拆分脚本，不访问数据库。固定版的默认规则分派不显示这条直接诊断；使用 `--soar-rule-policy` 时可从被抑制的发现中区分。

**格式化与终止符预览：** 离线使用 `--soar-rewrite standard,delimiter --client-delimiter //` 先规范格式，再添加客户端终止符。单独用 `delimiter` 会保留原有分号，例如 `SELECT 1;` 变为 `SELECT 1;//`。已存在的终止符不会重复追加，字符串内的 `//` 不算终止符。格式化保留未显式命名的投影表达式原文，避免改变外层查询依赖的列名。两者都是 `FORMAT_ONLY`，不会执行，也不计入性能收益。

**指定 SOAR 改写**（默认仅预览）：例如 `workload --digest digest.json --soar-rewrite alwaystrue,rmparenthesis,delimiter --format json`。规则按固定版注册顺序处理，不按参数书写顺序。没有完整样本时不会改写指纹。`rewriteSteps` 标明每一步的输入版本和未生成原因；`--include-sql --private-report new.json` 将完整 SQL 写入仅当前用户可读的新文件。默认离线，依赖列定义的规则需要按原有准入条件使用 `--mode analyze`。对可能改变结果、顺序或 DDL 语义的规则，还要逐名提供 `--accept-soar-semantics`；即使确认也不会执行。显式使用 `--mode compare --soar-rewrite or2in` 时，程序可验证规则序列实际生成的最终候选；不会执行格式化、改变语义、仅访问路径的预览。该入口目前要求两侧都是同一普通 InnoDB 表上的有界列投影，不接受排序、截断、联接、聚合或子查询。比较列标签、JDBC 类型信息以及无序结果多重集（含重复与 NULL），每侧每轮最多 10,000 行、8 列、每格 256 字节、合计 2 MiB；越界不宣告等价。1 对预热后交替实测 8 对；只有能归属到本连接本次 SQL 的实际计数才参与收益结论。`measurement.candidatePath` 指向接受实测的报告候选，无法验证时查看 `verification.reasonCode`。

**COUNT 的离线对照：**普通 `--soar-rewrite countstar` 仍要求证明非空，排除外连接补 NULL 并保留列标签。仅对照固定版文本时，可离线单选 `--soar-rewrite countstar --accept-soar-semantics countstar`。例如 `COUNT(col)` 变为 `COUNT(*)` 会把 NULL 行也计入；固定版甚至可输出无效的 `COUNT(t.*)`。它不是可执行优化，不进入 analyze 或 compare。

**OR 转 IN 的两种模式：** `--soar-rewrite or2in` 的普通候选仍需要列归属和比较类型的证明。无库时可单独指定 `--soar-rewrite or2in --accept-soar-semantics or2in` 查看单表、基础表 JOIN 或 UNION 分支的兼容预览：同一括号层内的同列等值或 IN 分支可合并，原文相同的常量只保留一次。不会把不同表、不同括号层或混合类型的常量勉强合并。此模式不验证等价，不运行 SQL；要做真库比较，请使用普通模式，不加语义确认开关。

**JOIN 的 OR 预览：**例如 `SELECT x.id FROM t x LEFT JOIN u y ON x.k=y.k AND (y.id=2 OR y.id=3) WHERE x.id=1 OR x.id=2`，程序将括号内条件改成 `y.id IN (2, 3)`，WHERE 改为 `x.id IN (1, 2)`，不把 ON 条件移到 WHERE。固定版不会直接替换没有括号包围的 ON 根 OR。不同别名的同名列不合并；歧义列不猜测归属。只用于显式离线对照，不放宽在线验证权限。

**写语句与 UNION 的 OR 预览：**同一离线开关也适用于单表 UPDATE、DELETE 的外层 WHERE 和 INSERT/REPLACE SELECT 的受支持读取分支。例如 `UPDATE t SET k=5 WHERE id=1 OR id=2 ORDER BY id LIMIT 10` 预览为 `UPDATE t SET k=5 WHERE id IN (1, 2) ORDER BY id LIMIT 10`。不改写赋值、目标列清单、排序或行数限制。UNION 各分支独立解析表别名，证据位置相对完整原文。未绑定参数、无法绑定的限定名或不支持的分支会让整个预览失败。写语句候选只供审阅，不能进入 analyze 或 compare。[26 个固定版对照](benchmarks/business-sql/acceptance/2026-12-12-or-writes/README.md)。

**分组 HAVING 的离线对照：** `--soar-rewrite having --accept-soar-semantics having` 可在没有数据库时展示把单表直接分组键条件前移到 WHERE 的完整候选；已有 WHERE 会保留括号。这个开关单独使用，不确认列类型、排序规则或返回结果，不能用于 analyze 或 compare。聚合条件或聚合别名不前移。普通 `--soar-rewrite having` 不变，对分组查询仍要求表结构证据。

**单表星号去重的两种模式：**普通 `--soar-rewrite distinctstar` 要求证明可见投影包含非空唯一键。若只想对照固定版 SOAR 在无表结构时会怎样改写，可离线单独指定 `--soar-rewrite distinctstar --accept-soar-semantics distinctstar`。对 `SELECT DISTINCT f.* FROM film f`，私有报告会给出 `SELECT * FROM film f`；表中有重复行时两个结果不同。这种输出只标记为语义变化预览，不进入 analyze 或 compare，不作为性能收益。多表、非星号投影或 `COUNT(DISTINCT *)` 不生成这种预览。

**固定版恒真条件对照（只供离线预览）：**通常使用 `--soar-rewrite alwaystrue`，按 SQL 三值逻辑生成候选。只有确实需要查看 SOAR c12ae96 的不同输出时，才单独选择 `--soar-rewrite alwaystrue --accept-soar-semantics alwaystrue`。后一种模式按简单整数/字符串字面量的字节比较，可能连 OR 中的真分支也删除；程序标记 `SEMANTICS_CHANGE_PREVIEW`，analyze 和 compare 都拒绝这种模式。完整 SQL 只写私有报告，不作为优化收益。例如对 `WHERE 1=1 OR 2=3`，普通模式保留全部行，固定版预览却保留 `WHERE 2=3`。当前固定版预览处理单 SELECT 查询块或受支持单表 UPDATE/DELETE 的 WHERE，不推断转义字面量或跨块表达式。

**成员子查询的两种输出：**日常优化使用 `--mode analyze --soar-rewrite sub2join` 并提供已确认的样本和隔离只读连接。仅为对照固定版回调，可离线单选 `--soar-rewrite sub2join --accept-soar-semantics sub2join`。后者假设列字典完整，只处理不同单表间的单列 IN 或 NOT IN，输出标记 `comparisonOnly: true`。它可能改变重复行、丢失 OR 分组，甚至引用未加入 FROM 的表。文本与 JSON 都说明风险，完整 SQL 仅写入显式私有报告；不进入 analyze 或 compare。[28 条双版本对照](benchmarks/business-sql/acceptance/2026-12-12-subquery-reference/README.md)。

**只查元数据的显式改写：**如果普通 EXPLAIN 入口不接受该 SQL，单独指定 `--mode analyze --soar-rewrite having`、`distinctstar` 或 `countstar` 仍可为已确认的本库单表样本检查结构。单独指定 `sub2join` 还可处理内外层各引用一张本库基础表的成员子查询（可为同表不同别名），例如 `SELECT DISTINCT o.id FROM orders o WHERE o.id IN (SELECT k.id FROM keys_t k)`。程序先校验完整结构，再读取两侧表定义；同一张表只读一次。不能确认类型、NULL 或重复行语义时不生成候选。单独指定 `star2columns` 时也可展开本库 JOIN、UNION 中的投影星号；先确认每个分支的所有来源都是持久基础表，再用程序生成的 `LIMIT 0` 查询读取可见列顺序，不读取结果行。此路径不向数据库提交原 SQL 或候选，报告为 `REWRITE_METADATA_ONLY`，没有实际扫描或耗时字段。例：`SELECT COUNT(k) AS n FROM t` 只有确认基础列非空才生成候选；`SELECT DISTINCT * FROM t` 不能证明可见投影含非空唯一键时保留去重；`SELECT COUNT(k) FROM t GROUP BY 1` 的分组序号指向聚合项，返回 `AGGREGATE_GROUP_ORDINAL` 而不连库。这些 SELECT 入口要求样本确认和受支持的语法；除下面列出的组合外，元数据回退只接受单条改写规则。

**组合展开和去重或计数：**使用 `--mode analyze --soar-rewrite distinctstar,star2columns` 时，程序先展开星号，再检查能否去掉 DISTINCT。也可将 distinctstar 换成 countstar 或同时选用两者。例如 `SELECT x.*, COUNT(y.id) AS n FROM x LEFT JOIN y ON x.id=y.id GROUP BY x.id`，若 x.id 是主键，可展开 x 的可见列，但右表可能补 NULL，不能把计数改为 COUNT(*)。跳过的步骤不增加版本号；后续证据指向最近一次成功改写的 SQL。该元数据回退不支持 compare。[双版本对照及反例](benchmarks/business-sql/acceptance/2026-12-12-select-projections/README.md)。

**外连接和 UNION 的计数：**单独指定 `--mode analyze --soar-rewrite countstar` 也可审核支持范围内的本库 JOIN 和 UNION。多表计数需要限定列来源。例如 `SELECT COUNT(l.id), COUNT(r.id) FROM l LEFT JOIN r ON l.id=r.id`，即使两个 id 都声明为 NOT NULL，也只把左侧改为按行计数，并保留原输出标签。右侧只有在同一查询块的 WHERE 明确排除对应列的 NULL 时才可改写；ON 中的非空条件不够。UNION 分支不共享非空证明。此路径只读元数据，不执行样本或候选。[双版本实测与反例](benchmarks/business-sql/acceptance/2026-12-12-count-blocks/README.md)。

对 `INSERT INTO`、`REPLACE INTO`，单独指定 `--mode analyze --soar-rewrite insertcolumns` 可预览目标列名。例如，若表的可见列依次是 `sku`、`qty`，输入 `INSERT INTO stock VALUES ('A',2)` 会得到候选 ``INSERT INTO stock (`sku`, `qty`) VALUES ('A',2)``。支持等宽的多行 VALUES 和受支持的本库 SELECT/UNION 来源。只查表定义和零行结果的列信息；列数不符时不补默认值、不改写成部分列写入。可同时请求 `--soar-index-advice` 检查来源索引，两项分别校验；不执行样本或任一建议，也不进入 compare。

对本库的 `INSERT/REPLACE INTO … SELECT *`，可单独指定 `star2columns` 或使用 `--mode analyze --soar-rewrite star2columns,insertcolumns`。例如来源和目标都有两列时：

~~~sql
-- 原 SQL
INSERT INTO stock SELECT s.* FROM staging s;
-- 先展开来源，再补目标列。完整版本只在显式私有报告中提供。
INSERT INTO stock SELECT `s`.`sku`, `s`.`qty` FROM staging s;
INSERT INTO stock (`sku`, `qty`) SELECT `s`.`sku`, `s`.`qty` FROM staging s;
~~~

两个规则即使反序指定也按上面的顺序处理。已有显式目标列时不重复添加；列数不符、同名临时表遮蔽或来源跨库时，不输出部分改写。公开报告中每一步的位置相对于该步的 `inputSource`。这只是预览，不能据此推断写入效果或耗时。

**采样阈值与行数保护：**在 `workload --mode analyze --soar-index-sample-rows 8 --soar-config policy.json` 下，配置 `{"min-cardinality":50,"max-total-rows":4}` 表示只排除低于 50% 的已评分列，等于 50% 保留。只影响 `indexSample.rankedAdvice`，不覆盖原始结构建议。仍需隔离只读目标和样本确认，配置不能代替显式行数许可；`min-cardinality` 与 `--soar-index-min-percent` 不可同时指定。

指定 `max-total-rows` 时，实际使用两个上限的较小值。0 禁用采样事务；正数时，在同一快照内先用只返回常量的查询探测是否存在上限外的第一行，单独记录 `rowGuardRequests`。超限不做 COUNT(DISTINCT)，不推算散粒度。仅为复现固定版，可加 `--soar-index-fixed-over-budget`（配置上限须为 1 至命令行上限）。确认超限才使用 50% 排名假设，写入 `fixedPolicyAssumptions` 并标记 `measured:false`，不会混入 `counts`。权限不足、空表、超时均不是超限证据。见[双版本对照](benchmarks/business-sql/acceptance/2026-12-12-sampling-budget/README.md)。

**唯一键的索引采样口径：**`--mode analyze --soar-index-sample-rows 8` 在隔离只读目标上按快照测量；单列非空唯一键可用结构证明跳过计数，可空唯一键默认不能。只有要复现固定版 SOAR 的排名时才添加 `--soar-index-fixed-unique`：这会让可空单列唯一键也按 100% 排名，不读取其数据。报告将这种假设放入 `indexSample.fixedPolicyAssumptions` 并标明 `measured:false`，不会混入实测的 `counts` 或非空唯一性证明 `uniqueColumns`。`aggregateRequests` 是提交的聚合采样 SQL 次数，不包括字典读取；一条聚合可同时测多列。

**有序 DDL 与索引建议：** `--ordered-ddl script.json` 单独接收有序的 DDL 字符串数组（每项一条，最多 128 项），输出 ALT.002。用 `--soar-rewrite mergealter --accept-soar-semantics mergealter` 请求合并预览；默认不跨表重排，不用 digest 的时间排名代替迁移顺序。若已确认表之间没有外键或迁移顺序依赖，离线时可额外指定 `--independent-ddl-targets`。结果按表首次出现的顺序分组，保留组内子句顺序；任一组不支持就不输出部分候选。公开报告只给脱敏预览，完整 SQL 数组仅写入显式指定的私有报告。这些候选不会执行。

`--soar-index-advice` 为查询和写语句读侧输出带原文位置的单列假设（SCHEMA_UNVERIFIED）。离线 DDL 使用本次配置的 `index-prefix`（默认 `idx_`），`NAME_NOT_CATALOG_CHECKED` 表示未检查名称占用；不能表示首选名时保留匿名预览。复合候选默认最多 3 列；启用 `--soar-rule-policy` 时默认最多 5 列。空配置文件或只改索引名前缀不会改变列数；显式设置 `max-index-cols-count` 在两种模式下均优先，设为 0 也会关闭单列提示。在显式 analyze 模式，对准入并证明来源的查询/写语句还给出按持久表分组、避开现有名字的 ADD INDEX 文本；纯元数据审查不 EXPLAIN 或执行 DELETE/UPDATE。无库结果不证明索引不存在、也不计为改写或实测收益。

无库兼容模式中，读取物理建议请看 `indexAdvice.suggestions`。如需对照固定版 SOAR 展示的 DDL，合并每条建议的 `fixedReferenceTargets` 与阶段级的 `indexAdvice.unattachedFixedReferences`（没有时视为空）。后者可能包含外连接保留侧或 SQL 别名；两种参考记录都标记为 `comparisonOnly: true`，不应作为要创建的物理索引。

在线 `--mode analyze --soar-rule-policy --soar-index-advice` 下，物理候选只在 `catalogIndexAdvice.tables`。固定版在外连接保留侧额外展示的等值键单列于 `catalogIndexAdvice.additionalFixedReferences`，标为 `comparisonOnly: true`。同表外连接同时满足两种条件时，按连接边和原始操作数次序合并展示，不再额外追加保留侧的单列。比如 `t x LEFT JOIN t y ON x.a=y.b` 的物理查找侧为 y(b)，固定版对照为 (a,b)；已有 (a,b) 时对照可以为空，不能据此删除 y(b) 的建议。同一物理表自连接或顶层 UNION 的固定版合并展示在 `catalogIndexAdvice.fixedReferenceView`，它是独立对照视图，不要再与物理候选拼接。实际建议不会把不同物理表的列拼成一个键。对于不同表的顶层 UNION，固定版可能把未限定的同名列绑定到字典最后一行。仅在兼容展示中复现这一行为：`basis=FIXED_UNQUALIFIED_UNION_DISPLAY`，`displayBindings` 同时记录实际归属和显示归属；`orderGuaranteed=false` 表示数据库未保证字典行序，不能依此建索引。这些参考不参与实际索引候选、采样或替换计划，不表示优化器会使用该键。

**审核配置与计划解读。** `--soar-config policy.json` 使用固定 SOAR 的选项名（JSON 对象，不是整个 SOAR YAML）。例如：

```json
{"max-in-count":10,"max-index-cols-count":5,"allow-engines":["innodb"],"blacklist":["^show "],"explain-max-rows":10000,"show-warnings":true,"show-last-query-cost":true}
```

计数选项、DDL 允许名单/前缀和索引字节预算按请求生效；配置拼写、类型、范围错误直接报错。`blacklist` 针对导入的归一化指纹，`blacklist-sql` 是可选的原文过滤扩展；被跳过的模板仍参与排名与占比，不做诊断、改写、索引分析或 JDBC 请求。阈值选项 `spaghetti-query-length` 与 `--max-fingerprint-bytes` 不要重复指定。

在已准入的 `--mode analyze` 上，加 `--soar-explain` 同时输出两份筛查结果，不执行样本 SELECT：

- `jsonPlanScreen` 复用普通 JSON EXPLAIN，不增加请求。按 `locations[].path` 关联 `originalPlan[].path`；支持访问方式、缺少 ref、每次扫描的预计行数和过滤比例。JSON 没有传统 select_type，返回 `SELECT_TYPE_UNAVAILABLE`，不会推测查询块类型。
- `traditionalPlan` 另发一次 TRADITIONAL EXPLAIN，保留行路径、select_type 筛查及独立词条。只有显式打开 `show-warnings`、`show-last-query-cost` 才追加对应的会话查询。告警正文仅写入私有报告。
- 两种格式使用同一份 `--soar-config`，但按各自的节点或行定位，不能按数组下标把不同计划强制配对。预计行数和成本均非实际扫描行数或实测耗时。

加 `--soar-trace` 可在隔离会话上采集**普通 EXPLAIN** 的优化器 trace，不执行样本 SELECT。trace 仅在与本次语句对应时使用；截断、权限不足和不可采集分别报告。私有报告可包含完整 trace 和服务端告警文字；公共报告不含这些内容。

**可选的实际观察。** 在 `workload --mode compare` 上加 `--soar-profile`，对已准入的分组 YEAR 比较复用一次预热查询，报告该语句的阶段与秒数；不额外执行样本，不把 profiling 开销纳入交替计时。无法唯一定位本次查询时不返回旧阶段。此入口不是任意 SELECT 或写语句的 profiler。

在 `workload --mode analyze` 上加 `--soar-index-sample-rows 128` 可启用有界索引采样；可配 `--soar-index-min-percent 10`。报告区分唯一键元数据证明与快照样本中的非 NULL 去重数、采样行数和百分比。样本比例不是全表基数或收益估算；命令不应用建议的 DDL。

**索引建议来源**：离线建议和已核对目录的 ADD 候选包含 `sources`。每个来源给出语句内从 0 开始的查询块编号 `queryBlock` 和该块可见的表名或别名 `alias`；物理表见候选的 `table` 或所在表分组。自连接和 UNION 各分支分别构造候选，不会把两个来源的列拼成复合索引。只有物理表、列序、前缀长度完全相同时才共用一条 ADD 预览，此时保留所有来源。编号不能跨 SQL 用来识别同一张表。

**已有索引审核**（显式 analyze）：`--soar-schema-index-page 8` 单独列出当前隔离库最多 8 张可见持久基础表的索引重叠（1–32）。下一次用 `--soar-schema-index-after <nextAfter>` 继续。不跨库、不读取业务行，不计入慢 SQL 排名。没有准入的样本不会另开 JDBC。表级证据保留列顺序、升降序、前缀长度和唯一约束；权限或元数据不足不能视为无重复。
报告用 `schema`、`after`、`pageSize` 标明本次请求的范围。成功列出一页后，`inspectedTableCount` 是本页实际检查数，等于完整、部分、未确认持久表、读失败四类计数之和；不是全库表数。若连本页清单都未取得，不返回这些计数；只有成功读到空页才报告 0。DROP 复核失败单独记录，不增加表读取失败数。

只有已人工复核外键、索引提示、其他业务负载和 DDL 风险，才传 `--reviewed-index-drop orders:idx_a:idx_ab`。它只在本页找到指定的普通旧索引并再次证实保留索引已存在且严格覆盖时输出 DROP 文本，不执行、不处理主键、不把尚未建好的 ADD 建议当作覆盖证据。分页不是跨请求的一致性快照；扫描期间若有 DDL，请重做审核。
同时加 `--soar-index-advice` 时，本页已有普通索引若是某条待建候选的严格左前缀，`schemaIndexReview.proposedReplacements` 会定位原 ADD 的 `addEvidencePath`。该项依次提示复核 ADD、确认新索引已安装、核查依赖和负载、再单独请求 DROP 预览。它不产生 DROP SQL；不同列顺序、方向、前缀长度、其他 schema 或约束键都不算替代。

**索引重名诊断**。显式 `workload --mode analyze --soar-index-advice` 对已准入的单条 `CREATE [UNIQUE] INDEX`、`ALTER TABLE … ADD [UNIQUE] KEY/INDEX` 检查隔离库内的同名索引。判断依据是目标持久表的真实索引名，不是索引列相同；临时表遮蔽、字典不完整或不可见都不作确认。`EXISTING_INDEX_NAME` 会定位输入中的索引标识符，关联固定版 `IDX.001` 和 MySQL 1061；不会执行输入 DDL，也不代表 MySQL 已实际返回错误。

`--ordered-ddl` 的 `indexNameHistory` 则只根据显式声明顺序，在内存中推演同一张表的简单建索引、删索引和改名。源码中同名的两个键或推演出的占名冲突会定位到第二次声明。历史不是执行记录：结果以之前的 DDL 成功为前提；缺起始定义、未建模的变更或已知失败后的步骤各有原因码。不从耗时排名推断执行顺序，也不把这项功能当作完整虚拟数据库。

**在某一步 DDL 后审核查询。** 给 `workload` 同时传入 `--ordered-ddl changes.json --ordered-index-probe probe.json`。例如，若 changes 依次为建表、增加 state 列、给 state 加索引，下面的输入选择“列已增加、索引尚未增加”的时点（下标从 0 开始）：

```json
{"afterStatement":1,"query":"SELECT id FROM tasks WHERE state=7"}
```

结果在 `orderedDdl.indexProbe`。它按声明顺序投影表、列和有序键，复用查询块列绑定和普通索引建议规则；不执行查询或 DDL，不回显查询原文。将检查点移到建索引之后，已覆盖的候选不再建议。只有可从输入证明的结构才参与审核；历史未声明、列绑定失败、不支持的 DDL 或失败的前提会分别报告。此输出以隔离 InnoDB 环境和先前 DDL 成功为前提，不含实际执行计划、扫描量或性能结论。

**v0.6.6 的边界。** 单表、无库名前缀的 `DROP TABLE t` 只更新显式顺序历史：已声明的表返回 `TABLE_DROPPED`，之后同名 CREATE 不继承旧索引；未知表停止投影。多表、IF EXISTS、跨库删除不在此合同内，不扩展 scratch 执行权限。默认索引策略下，单个实例不同 ON 边的查找列分开，首条可用边可与本地过滤组合；不推断驱动表或最优顺序。相关子查询 WHERE 合取等值只使用已绑定的外层列作为参数，不以它为外层建键。例：`SELECT id FROM tickets WHERE EXISTS (SELECT 1 FROM peers WHERE peers.a=tickets.b)` 可提示内表 peers(a)，不是收益保证。

`sub2join` 的元数据预览和自动实测仍是两条路径：完整唯一键覆盖的正向等值可直接连接，其他情况先过滤再按内键分组。NOT IN 必须区分 NULL 与空集。不要把预览当作已执行或已验证的生产优化。

**未注册的分组函数（P19）：** `workload --digest digest.json --direct-groupbyconst --format json` 仅在离线模式复现 SOAR 直接函数移除纯字面量分组的行为。该选项不属于 `--soar-rewrite`，不会自动应用、实测或计为已优化。原 SQL 的证据区间位于 `directGroupByConst.locations`，完整预览仅写显式私有报告。删除按常量或投影序号分组可能改变返回行数。

**在一次性库中验证有序 DDL 错误（可选）：**
`workload --digest digest.json --ordered-ddl ddl.json --ordered-scratch-mysql 8.0.44 --format json`。必须有可用的 Docker CLI 和已下载的对应 MySQL 镜像（也支持 8.0.20）。仅此开关允许在新建、无网络的临时容器里执行单独提供的有序 DDL；不接受业务 DSN，不执行 digest 代表 SQL，不从业务库复制表。表结构和外键依赖必须按顺序包含在数组中。默认仍只推演，不运行 Docker。

每批最多 32 条；只接收简单的 CREATE TABLE 和 ALTER TABLE ADD（有界列定义、主键、索引或外键），全批预检通过后才启动。容器禁止发布端口，数据在限额 tmpfs；审核账号只具有临时 schema 内的必要权限。首个服务端错误停止该批。报告 `orderedDdl.scratchBuild.steps` 区分真实语句错误、临时环境不可用和未准入；记录顺序、错误号与 SQLSTATE，不原样输出服务端错误文本。退出 0 可含诊断，环境失败或清理未确认退出 1，参数错误退出 2；清理异常时保留本次随机容器名供核对。与采用来源快照的上游结果对比时必须先确认相同的初始表结构。

**固定 SOAR 诊断与原生诊断如何区分：** `workload --soar-rule-policy` 兼容固定版本的规则分派。比如它会在 `WHERE 'word'` 报 RES.007；这不是 MySQL 将该表达式求值为真的证明。分组名与计算投影别名文本相同可报 CLA.010，即使没有字典能确定列归属；重复表名也可能来自不同库或不同查询块。这些兼容性发现不参与改写准入，不会触发 JDBC。问题是“如何模仿上游审核”还是“实际绑定到哪一列”时，应分别看固定策略的文本证据和原生的查询块/字典证据。

在固定策略下，`ERR.000` 表示固定 SOAR 内置方言不接受某种语法，不是 MySQL 返回了错误。程序标出原文区间和 `grammarFeature`，`observedServerError` 为 false，没有伪造的 MySQL 错误号。例如 MySQL 合法的 `CREATE TEMPORARY TABLE`、`SELECT ... INTO @v` 也可能收到这个诊断；不能据此拦截迁移。当前覆盖的是已核对的语法分支，不是完整 TiDB 语法验证器；无命中不代表 SQL 合法。未加 `--soar-rule-policy` 的原生审核和执行准入不变。


单独指定 `workload --mode analyze --soar-index-advice` 时，已确认的本库 SELECT 如果超出普通 EXPLAIN 白名单，但在索引分析支持的语法内（例如 `WHERE flag <=> 314`），仍可根据持久表定义、列类型和现有索引生成建议。报告标为 `INDEX_METADATA_ONLY`：没有执行样本或建议，也没有实测耗时或扫描行数。除非另行启用有界采样，不读取业务行。元数据不完整时返回 `PARTIAL_METADATA`，不把它解释为缺少索引。

**为什么没把排序列加到索引？** 核对表结构后，SDK 和 workload 报告中的
`indexSuffixOmissions` 按查询块列出结构性原因。例如，对
`WHERE a=1 ORDER BY b DESC,c ASC`，程序可保留过滤键 `a`，
并以 `MIXED_SORT_DIRECTIONS` 说明为何未追加这组排序键。显式启用
`--soar-rule-policy` 时，当前块只有排序而无 WHERE 会报告
`ORDER_WITHOUT_WHERE`；默认目录分析保留原有策略。返回候选不代表 MySQL 一定免排序。

**逐步复核改写**：`rewriteSteps` 按注册顺序输出。第一步的 `inputSource=example.query`
指向输入摘要里的原始样本；后续若有成功改写，该字段是相对该条目私有对象的 JSON Pointer，
例如 `/rewriteVersions/0` 指向第一次生成的完整 SQL。跳过或拒绝一步不会推进
版本。位置使用 UTF-16 的左闭右开区间，不能拿原 SQL 或脱敏后的 SQL 去切后续版本的位置。
完整中间文本只在显式指定的私有报告中提供，公开报告中的指针不含 SQL 文本。

## v0.6.3

显式只读实测，不执行 DDL，也不自动替换业务 SQL。使用既有 compare 或授权 workload 的隔离库参数与 `--auto-optimize`，二选一：

- `--auto-shape orKeys`：如 `SELECT id FROM t WHERE a=1 OR b=2 OR a=3` → `SELECT id FROM t WHERE a IN (1,3) OR b=2`。单表无别名直接投影；2–16 个列在左侧的整数等值，最多两列且至少一列重复。反向等值、混入源 IN、文本或 NULL 常量不在此入口范围，不代表无法诊断。
- `--auto-shape semiKeys`：如 `SELECT id FROM t1 WHERE id IN (SELECT id FROM t2 WHERE id IN (1,2))`。外层 WHERE 只有正向单键 IN；同域同符号整数，内层可无过滤、使用原有简单合取、同键两项等值 OR 或 2–16 项非负整数 IN。拒绝 NOT IN、隐式相关、别名遮蔽及超域值。

沿用单次签发和服务器计量限制。无损表示受原 SELECT 解析器限制，超出有符号 long 表示能力的值不强制改写，即使列为 BIGINT UNSIGNED。公开报告不包含 SQL；请按既有私有报告选项查看完整候选。

### v0.6.4

已绑定列的 BETWEEN / NOT BETWEEN 复用隐式比较诊断，不自动更改引号。传统计划的 filtered 先按十进制比较，JSON 和传统计划均检查百分比范围；估计比例不代表真实检查行数。未增加生产开关。见[限定范围与三版真库复核](benchmarks/business-sql/acceptance/2026-12-23-soar-effective-v064/README.md)。

### v0.6.5：带过滤条件的 COUNT 预览

显式 workload analyze 使用 `--soar-rewrite countstar`；SDK 使用 `MysqlAdvisor.rewriteCountStar(connection, sql)`。在原有非空证明之外，单表 WHERE 顶层合取中，普通有符号 INT 列与 0..2147483647 的十进制整数字面量直接比较（=、<、>、<=、>=，允许交换操作数），可为该列提供非空证明。按查询块和聚合参数独立判断。命中时保留投影标签，并以 `non_null_int_filter` 定位谓词。

```sql
SELECT COUNT(k) AS n, COUNT(z) AS nz FROM cnt65 WHERE k >= 1;
-- 预览
SELECT COUNT(*) AS n, COUNT(z) AS nz FROM cnt65 WHERE k >= 1;
```

不从 OR、ON、HAVING、其他查询块或不同列借用证明。这里的非空性只针对过滤后留下的行，不是表结构变化。只返回预览，不自动执行，不声称更快。
