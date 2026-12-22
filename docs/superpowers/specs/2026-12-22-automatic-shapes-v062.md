# MySQL Plan Advisor v0.6.2 设计：更多业务 SQL 可改写、可复测

2026-12-22 · 待审核，未实施。基线 [v0.6.1](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.6.1)（b00ca1b）。[实施计划](../plans/2026-12-22-automatic-shapes-v062.md) · [上版验收](../../../benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md)

## 1. 用户要得到什么

给出一条有实值的 SELECT，程序指出哪个谓词可改、给出完整候选 SQL，在隔离只读 MySQL 的同一快照核对两边结果，并直接报告计划、实际检查行和服务端耗时。不能改、不能测、测了没有收益必须分开。用户不需要手动拼 SQL、比对两个文件或依赖模型下结论。

v0.6.1 的双库索引实验只允许 rows/group2。历史 business-v04 的 40 条在**双库**形态下均未准入，不是单库 40 条都不会改。本版先扩大**单库原文与改写**的验证范围，避免把 SQL 收益与索引、数据分布差异混在一起。没有授权的业务样本，以下优先级是基于现有语法边界和可构造反例，不声称代表线上慢 SQL 占比。

|优先级|基线能力与缺口|新增显式形态|本版不做|
|---|---|---|---|
|P0 JOIN|join/join3/self/outer 已能处理特定 DATE；businessJoin 每条边只有一个等式，dateFilter 要求整个 WHERE 是日期等值|joinKeys：两或三表显式 INNER JOIN，允许复合键、任一已绑定表上的 DATE 及额外整数过滤|连接重排、删除 JOIN、外连接谓词迁移、四表|
|P0 子查询|semi 支持简单正向 IN；exists 只允许单键相关等值，无内侧过滤|existsKeys：带内侧过滤的一至两键正向 EXISTS，或无过滤的双键 EXISTS，先过滤再按完整键去重|NOT IN/NOT EXISTS、标量、嵌套、多子查询、任意去相关|
|P1 分组|group2 已能下推 1–3 个分组键的等值条件、保留受限 COUNT 门槛|groupRange：同一整数分组键的单边或双边范围，允许其他键的等值条件及保留聚合门槛|任意 HAVING、按表达式分组、ROLLUP、窗口、跨 JOIN 聚合|

三项都须有真库正例才能声明本版完成。只增加现有 --auto-shape 的枚举值，不扩大旧值；旧负例在原命令下仍拒绝。每条至多一个候选，不搜索组合。不做新服务、插件框架、公共 SDK 类型或通用代数优化器；不引入依赖。严格全表校验、双库多表证明和多参数授权扩展不列入本版。

## 2. 入口、数据流与可见性

以下为拟交付命令，尚不可用于 v0.6.1。另两类只需换形态及输入。

```sh
java -jar "$JAR" compare --auto-optimize --auto-shape joinKeys \
  --isolated-readonly --url jdbc:mysql://localhost:3306/qa --user reader \
  --password-stdin --sql-file query.sql --format json --save-json new-private.json

java -jar "$JAR" workload --digest digest.json --mode compare --auto-optimize \
  --auto-shape existsKeys --top 5 --isolated-readonly --target-profile isolated.json \
  --password-stdin --format json
```

- 单条 compare 和 workload 的已授权代表 SQL 共用一条证明与测量路径。workload 仍按导入累计耗时选 Top N，不按候选数、估算或测试耗时重排。一批一个显式形态；不匹配项保留排名与拒绝原因，不自动试遍其他形态。按现有私有报告契约取完整 SQL。
- 新值要求自动比较、隔离确认；拒绝 --replay-file、--index-schema、--expect-index、外部改写、手工候选及调试式 SQL 透出组合。参数错误零连接；单条非法 SQL 零连接，批量逐项检查，非法项不发 JDBC，不影响其他授权项。无隐式降级。inspect 的占位符能力、verify、默认 compare、双库旧准入不变。
- 复用 AutomaticShape.Kind、MysqlAdvisor.prepareAutomatic、AutomaticComparison.prove/admitted、inspectAutomatic 和 explainGenerated。新增值纳入 business()、restricted()、生成物签发和脱敏路径；检查所有枚举 switch 及硬编码集合。只对本次已签发的目标放行，复用的是**本次调用**的 AST 匹配和证据，不缓存跨连接证明。
- 一个原文解析树：解析时用 QueryScope / ColumnResolver 绑定块、别名、列及 UTF-16 左闭右开位置。每个规则直接消费绑定节点，记录匹配、前提和编辑范围；诊断与构造不各做一次独立搜索。生成物另行解析以核验约束，不把重解析用于重新挑规则。不用正则或 SQL 字符串包含推断归属。
- Q0、Q1 只接受单条确定性 SELECT。拒绝库限定名、视图/临时遮蔽、CTE、UNION、隐式跨库、多语句、未绑定参数、变量、提示、锁、文件输出、任意函数、SELECT DISTINCT、星号投影、ORDER/LIMIT 和形态外子句；仅有下文明确允许的聚合 COUNT(*)。简单显式表别名、全限定列、显式投影；无同名表复用、别名遮蔽或标签冲突。旧路径按旧规范。
- 连接后先做 WorkloadOnline.target 和只读一致性快照。复用持久 InnoDB 定义、零行绑定、元数据复核和列类型预算；任一引用表或列无法确认则不提交业务 SELECT。仅在证明成功后读普通 EXPLAIN，再在同连接执行两条；不执行 EXPLAIN ANALYZE、DDL、DML、写测或索引实验。

## 3. JOIN：只改一处日期谓词

```sql
-- Q0
SELECT o.id, t.region_id FROM orders o
INNER JOIN tags t ON t.tenant_id=o.tenant_id AND t.k=o.state
WHERE o.tenant_id=7 AND DATE(o.created_at)='2024-02-29';

-- Q1
SELECT o.id, t.region_id FROM orders o
INNER JOIN tags t ON t.tenant_id=o.tenant_id AND t.k=o.state
WHERE o.tenant_id=7 AND (o.created_at >= '2024-02-29 00:00:00'
  AND o.created_at < '2024-03-01 00:00:00');
```

1. 每个 ON 仅一至两个由 AND 相连的普通列等式。逐边检查：一端来自新表，另一端来自已可见表，双键必须连到同一先前实例；允许左右互换。不接受重复键、常量连接、前向引用、断边、隐式连接、USING/NATURAL、外连接或自连接。列按实例而不是物理表名匹配。对应键必须同整数类型、同符号；可空，不要求唯一。
2. WHERE 展平顶层 AND，恰一处 DATE(限定列) 等于严格 ISO 日期，另允许 0–2 个限定整数列与非负十进制整数的普通等值，常量须在真实列域内。拒绝 OR/NOT 下的日期、两个日期目标、日期位于 ON、TIMESTAMP、非法日期及次日越界。日期列可来自任一表，元数据和 validDates 必须针对实际绑定表，不能默认左表。合法性检查可能扫描该列；每条至多沿用一次，不补做全表摘要。
3. 复用 SqlRules.RangeMatch 与 SqlRewriter.range，只替换该子谓词，必要时加括号；不可沿用旧版“整个 WHERE 等于编辑跨度”的假设。重解析检查投影、表实例、ON 树、其他过滤及常量不变，新增上下界均属于同一列。编辑前后未改片段保持原样。
4. 理由：合法 DATETIME 的日等值与当日零点至次日零点的半开区间等价；NULL 两侧都不通过 WHERE。不改变连接配对，重复键产生的行数必须完整保留。不要为消重擅加 DISTINCT。

## 4. 子查询：完整相关键先去重

```sql
-- Q0
SELECT o.id FROM orders o WHERE EXISTS (
  SELECT 1 FROM tags t WHERE t.tenant_id=o.tenant_id
  AND t.k=o.state AND t.active=1);

-- Q1
SELECT o.id FROM orders o INNER JOIN (
  SELECT t.tenant_id, t.k FROM tags t WHERE t.active=1
  GROUP BY t.tenant_id, t.k
) mpa_keys ON o.tenant_id=mpa_keys.tenant_id AND o.state=mpa_keys.k;
```

- 外层一表、只投影外层列，整个 WHERE 是一个正向 EXISTS。内层一张不同基表且有独立表别名，SELECT 1 常量无投影别名，无聚合、连接、排序或截断。只允许顶层 AND 的 1–2 对相关键和 0–2 个内层过滤；单键须至少一个过滤。过滤为内层限定整数列与域内非负十进制整数的 =、> 或 >=。不接受外层附加条件、第三层引用、OR、NULL 安全等号、表达式键或额外外部引用。
- 相关项用外层块 0、内层块 1 的绑定证明，允许交换等式方向。每对同类型同符号，内外两侧各不得重复使用键列，拒绝保留别名冲突。仅按源位置排序保存键对，不按列名分别排序。内侧过滤必须全部落在派生表 WHERE，不能提升到 ON 后或漏掉。
- 复用 semiTarget 的固定构造思路，不拼接未审核子树。生成物仅一条 INNER JOIN，派生表仅投影并 GROUP BY 完整内键元组，不带其余列；ON 逐对核对外键、派生输出及数量。验证外层标签、原表集合及原过滤常量，禁止多出来的目标。原 EXISTS 跨度与各键、过滤的证据分开，不能把生成物的块号冒充原文块号。
- 理由：过滤后的每个内键元组最多贡献一行；普通等号遇 NULL 不命中，外层重复保留。必须用“同键跨租户”“同键部分合格”“内键重复且外投影重复”反例捕获少连一列、过滤顺序错和外层 DISTINCT。MySQL 可能已使用半连接；物化更慢时明确不推荐。

## 5. 复杂分组：只移动整组恒定的条件

```sql
-- Q0
SELECT o.tenant_id, o.state, COUNT(*) AS n, SUM(o.amount) AS total
FROM orders o WHERE o.active=1 GROUP BY o.tenant_id, o.state
HAVING o.tenant_id>=100 AND o.tenant_id<200 AND COUNT(*)>=2;

-- Q1
SELECT o.tenant_id, o.state, COUNT(*) AS n, SUM(o.amount) AS total
FROM orders o WHERE o.active=1 AND (o.tenant_id>=100) AND (o.tenant_id<200)
GROUP BY o.tenant_id, o.state HAVING COUNT(*)>=2;
```

- 复用 GroupPush 的分组绑定与上限：一表，1–3 个互异限定整数键按原序投影；1–3 个显式 AS 聚合，仅 COUNT(*)、COUNT(整数列)、SUM(整数列)。拒绝别名碰撞、非分组列、数字序号、浮点、DISTINCT、表达式、隐式总计和窗口。
- 原 WHERE 最多三个已有的整数等式。HAVING 最多四个 AND 项；必须有同一分组键的一个下界或上界，也可各一个，运算符限 >、>=、<、<=。其余分组键仅普通等值。仅在已投影 COUNT(*) 时可保留一个 COUNT(*) >= 非负整数；不移动或改写聚合，不支持聚合别名或 SUM 条件。拒绝同侧多个界、跨键范围、OR、NOT、行值、反向比较。
- 只接受列域内非负十进制常量；使用 BigInteger 做整数端点和交集判断，不在 SQL 中改写开闭边界。相同键已有等值时若满足范围则范围冗余，否则冲突。上下界无可表示整数也算冲突（例如 >7 AND <8）。其他键沿用 group2 去重与冲突策略。冲突不造恒假 SQL；全冗余不发候选；有新增条件时仅追加有效项，列出删除的冗余项。保留 WHERE 原逻辑及 HAVING 聚合部分；无残项删除 HAVING。
- 理由：键谓词对组内任意行真值相同；NULL 键比较为 UNKNOWN，两种位置均过滤，保留组的所有输入行不变。核对 SUM 全 NULL、COUNT(col) 与 COUNT(*) 差异、空输入、边界、列标签/精度和警告。优化器可能自动下推，不保证实测提速。

## 6. 证据、决策与资源

|阶段|行为与验收|
|---|---|
|诊断与跳过|复用当前 findings、候选、verification、optimization 和 detailCode。形态不支持、绑定不明确、缺授权、元数据缺失、候选冗余/冲突、生成物复核失败分开；每项给固定原因和下一步。仅在既有码不够时新增明细码，如 JOIN_EDGE_UNSAFE、INNER_FILTER_UNBOUND、GROUP_RANGE_UNSUPPORTED。|
|计划|Q0/Q1 分别保留节点路径、块、访问方式、选键角色及估算行。EXISTS→派生表会改变块结构，证据无法配对时独立展示，禁止按数组下标相减。整句实际检查行不可分摊到节点，不把 EXPLAIN 估算当成实测。|
|一致性|同一快照预热 1 对、正式 8 对，轮换先后，共最多 18 次业务执行。复用 typed bag，列标签、JDBC 类型、精度、小数位、符号、NULL、行值及重复次数均须相同，忽略无序结果的顺序。每次与首个 Q0 核对，错结果、警告、越界、连接或签发漂移立即停，不允许补轮。|
|计量|同会话 performance_schema 的事件身份、ROWS_EXAMINED、TIMER_WAIT 换算 ms；展示每轮、中位数、差值和胜次。计数缺失不填零，不以客户端计时代替。空集可记录一致但不推荐；无计数、只降行数、无收益和回退分开。|
|推荐|沿用 OptimizationDecision.POLICY：结果一致非空、完整八对、至少 6 胜、服务端中位数降幅同时 ≥1 ms 和 ≥10%、检查行中位数不增。仅 RECOMMENDED 给赢家；结果一致但不达标为 NO_GAIN，缺必要证据为 INCONCLUSIVE。负收益明确显示，不强行输出“优化成功”。|
|预算与回收|每条语句 ≤5 秒，每次结果 ≤10000 行且 ≤2 MiB，单条命令或整批共用原 120 秒截止时间。新形态 workload 沿用默认 Top 10，并限制 --top ≤10，每批最多 180 次业务执行；超限拒绝，不静默截断。复用已有预算跟踪，不重设单条计时器来延长整批。元数据、日期核验、EXPLAIN、计数和清理另计请求并受总时限约束。超时独立 cancel/abort，迟到连接关闭，禁止重试。|
|展示|文本与 JSON 共用判断。公开输出仅形态、规则码、位置、角色、数值、原因及下一步；不含库表键名、SQL、常量、URL、账号、异常原文或行数据。私有文件排他创建、最小权限，仅私有渠道给完整 Q0/Q1，不能泄露密码和结果。沿用旧退出码，批量逐项保留失败，不以进程成功冒充提速。|

## 7. 完成定义

每个形态在 8.0.20、8.0.44、8.4.4 均有旧版不能签发而新版能完整比较的正例，另有错结果、计量缺失或更慢的反例。以计划冻结的适用实值样本比较准入、实测、结果一致、计量完整及推荐五个阶段；三版分别报告，不以三倍样本计覆盖。不得要求每类都跑出提速，不按最快轮挑数据。若只有样例语法通过、未验证结果或未公开失败原因，则不能算交付。既有版本的工作负载、双库、授权和脱敏门禁全部保留。
