# MySQL Plan Advisor v0.6.2 设计：优先补齐 SOAR 改写的自动验证

2026-12-22 · 按审核意见修订，待复审，未实施。基线 [v0.6.1](https://github.com/geekHypnos/mysql-plan-advisor/tree/v0.6.1)（b00ca1b）。[实施计划](../plans/2026-12-22-automatic-shapes-v062.md) · [上版验收](../../../benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md)

## 1. 交付目标与覆盖口径

用户给出一条已获准、带实值的 SELECT，程序应指出命中的 SOAR 规则、改动位置、完整候选 SQL（私有输出）、同快照结果是否一致、计划变化、实际检查行及服务端时间，最后说明推荐、不推荐或无法验证的原因。优先把已有预览和字典候选接到这一流程，而非增加规则数量。

固定 [XiaoMi/soar c12ae96ca63adac5eda38ca07b6d0fdf33a8552b](https://github.com/XiaoMi/soar/tree/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b)，不追 master。以[发布时逐项账本](../../../benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/ledger/release-rows.json)的 category + key 为身份，原始 CSV 中的“仅 SDK”是历史快照，不能直接当现状。

|维度|历史基线，不是本版通过数|本轮责任|
|---|---|---|
|语句审核|82 类，独立分母|保留既有解析与分派，非 SELECT 不进入实测|
|诊断|125 编号，123 个有效入口；JOI.003/004 上游未启用|回归已有编号、级别与证据；新增自动规则不得伪造 SOAR 诊断|
|改写|23 个注册名，20 个有行为；innull、or2union、join2sub 原样返回|逐名核对入口和已知差异，主攻 or2in、sub2join、having 的真实验证缺口|
|索引|21 项有入口|回归原有行为；兼容展示和实际物理建议分别报告，不新增建键实验|
|执行分派|19 项有入口|按原模式核对默认、显式、字典、预览和拒绝路径|

历史 183 项 workload 入口不等于 183 项等价。不得用单个百分比混算审核、改写、索引、分派；本版不声称消除所有物理索引差异。原 64 场景每版物理建议 38 同、24 异、2 上游错误，须保留差异归因。仅对同一构建有实际证据的项标“本次复测”，其他标“沿用历史证据/未测”。

### 1.1 两条验收线

**A. 固定行为。** 对同一输入、规则开关、元数据条件比较固定 CLI 或直接回调与 Java 对应模式。分别记录全文一致、固定格式化后词法一致、不变、差异、需字典、上游无输出/错误。另记实际结果相同、不同或未测。两边都不产生输出不自动算一致。保留[90 条离线回放](../../../benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/rewrite-inputs.json)和 23 项开关/反例/二次应用，不为通过测试改动冻结参照。

**B. 自动验证。** 同一输入逐项列出旧版和新版的诊断、预览、获准候选、完整测量、结果、计数及决策。只接受 Java 从可信 AST 重新签发的 SQL。固定版文本可能有错；仅测试夹具可在一次性库内执行经散列锁定、独立审查的参考 SELECT，产品不接受外部候选。安全替代 SQL 可以结果正确但文本不同，必须同时保留这个差异。上游错误、结果变化、未实测和仅预览都不能算自动验证通过。

### 1.2 固定样本与优先级

|优先级与规则|必须逐项核对的固定输入|新增在线目标|
|---|---|---|
|P0 or2in|rewrite_test.go:720/725/730/734/738/742/746；[20 条 JOIN 对照](../../../benchmarks/business-sql/parity/direct/or-join-cases.txt)|将已绑定的同列 OR 合并接到 JOIN WHERE；至少原文件第 1、12 条完成验证。单表已有行为另作回归|
|P0 sub2join|rewrite_test.go:508/513/518 + [25 条上下文](../../../benchmarks/business-sql/parity/direct/subquery-contexts.txt)|正向 IN 子查询带内层过滤；至少上下文文件第 6、22 条完成验证。不能用新增 EXISTS 代替 IN|
|P0 having|rewrite_test.go:218/222/226，对照 [SoarRewriteFixtureIT](../../../src/test/java/advisor/mysql/SoarRewriteFixtureIT.java)|已有严格文本域的分组键 IN 下推接入自动验证；三条原文均须保留排序并逐行核对|
|P1 本地扩展|独立清单|复合键 JOIN 日期范围、过滤/复合键正向 EXISTS、整数分组范围。单列业务增量，不冲抵以上要求|

共 13 条上游原例和 45 条项目固定扩展例，58 条按来源逐条登记；与 90 条历史回放有交集，不能相加。上表点名的 7 条是**至少完成实测的锚点**，不预设全部有收益或全部是新增。不得改写原例的投影、别名、排序或参数来提高覆盖。其余样本给出明确支持层次和缺口。若基线证明某条已支持，保留回归并另找增量；若安全前提不成立，停止该项并复审，不能放宽保护。

## 2. 接入与边界

沿用单库 compare 和 workload --mode compare，前者验证一条，后者按累计耗时取原 Top N。新值是有界的准入策略，不是新命令、SOAR 规则名或自动执行所有匹配的开关。旧值保留原契约。每个策略只分派到一个明确的 AST 目标，不按失败结果逐个尝试其他模式。

|拟新增 --auto-shape|首选 SOAR 能力|同一结构的本地扩展|
|---|---|---|
|joinKeys|JOIN WHERE 的 OR_EQ_TO_IN|JOIN DATE_EQ_TO_RANGE|
|semiKeys|正向 IN 过滤后按键去重回连|正向相关 EXISTS|
|groupFilter|单分组键 IN 下推|多键整数范围下推|

以下命令为设计，不是已发布接口：

```sh
java -jar "$JAR" compare --auto-optimize --auto-shape joinKeys \
  --isolated-readonly --url jdbc:mysql://localhost:3306/qa --user reader \
  --password-stdin --sql-file query.sql --format json --save-json new-private.json

java -jar "$JAR" workload --digest digest.json --mode compare --auto-optimize \
  --auto-shape semiKeys --top 5 --isolated-readonly --target-profile isolated.json \
  --password-stdin --format json
```

- 一批一个形态，保留原排名、未获准项及原因。只用独立授权的代表实值，不从 fingerprint 还原。新形态拒绝 replay、双库、外部候选、手工改写及公开 SQL 透出组合。非法组合或单条语法拒绝零连接；批量逐项拒绝，不回退到其他执行路径。旧 inspect、verify、双库 rows/group2 不变。
- 复用 AutomaticShape、SelectGuard、QueryScope/ColumnResolver、MysqlAdvisor.prepareAutomatic、AutomaticComparison.prove/admitted、inspectAutomatic、explainGenerated。使用同一次绑定和匹配的块、实例、列、UTF-16 半开跨度及规则证据做诊断和生成，不重新定位字符串。生成物独立重解析验证，拒绝新增表、谓词丢失、标签变化或签发漂移。一次至多一个候选，不拼组合。
- 仅接单条、确定性、受限 SELECT；拒绝跨库、临时遮蔽、视图、锁、多语句、未绑定参数、变量、提示、文件输出、CTE、UNION、窗口、DISTINCT、LIMIT、星号投影和形态外函数。表名只允许简单标识符。JOIN 必须显式别名全限定；单表块未限定列仅在下面两条明确的例外中凭元数据证明。ORDER BY 仅限 §5 的完整分组键排序。Q0、Q1 均受现有 10000 字符和 512 token 上限。
- 先核对只读目标、身份及直接权限，再开 REPEATABLE READ 一致性快照，确认所有持久 InnoDB 表、元数据锁和定义稳定。每个标识符须唯一绑定。只读普通 EXPLAIN；不做 DDL、DML、EXPLAIN ANALYZE、全表一致性摘要或换库。不得把离线 preview、SDK 的 PENDING_VALIDATION 或外部参考文本直接交给 JDBC。

## 3. JOIN：先复用 or2in

```sql
-- 对应 or-join-cases.txt:1
SELECT x.id FROM t x JOIN u y ON x.id=y.id WHERE x.k=1 OR x.k=4;
SELECT x.id FROM t x JOIN u y ON x.id=y.id WHERE x.k IN (1,4);
```

- 仅两或三张不同表的显式 JOIN ... ON 或 INNER JOIN ... ON。每边 1–2 对普通整数等式，一端新实例、一端已可见实例，双键连同一先前实例。键域同型同符号，不要求唯一；拒绝重复键、前向引用、断边、自连接、外连接、USING/NATURAL、逗号及 CROSS JOIN。
- 消费 SqlRules 的 OrToIn 匹配，仅取 WHERE 本身或顶层 AND 下一个完整纯 OR 子树。允许括号内同列链；各项必须绑定同块同实例同列，普通等值、同型可表示整数，保持值和重复次数。拒绝显式 NULL、类型混用、跨列/别名、NOT、ON 中改写及多目标。其他条件仅允许最多两个已证明的整数等式。NULL **列值**仍遵循 WHERE 三值逻辑。重解析验证 ON、投影、未动常量和括号语义不变。[历史 20 例预览](../../../benchmarks/business-sql/acceptance/2026-12-12-or-joins/README.md)保留原覆盖，不扩大 ON 实测。
- 独立 DATE 分支：WHERE 顶层恰一处 DATE(限定列)=合法 ISO 日期，可有同样的额外等式。使用 RangeMatch、SqlRewriter.range 和真正绑定表的一次 validDates；仅合法 DATETIME 改为当日零点至次日零点的半开区间。拒绝 TIMESTAMP、无效日期、次日溢出、OR 内日期或两个目标。仅改该谓词；NULL、分数秒、重复配对及跨租户结果不变。日期证明可能扫描该列，应单列成本。OR 与 DATE 同时可改时说明多目标并跳过，不组合或预跑。

## 4. 子查询：sub2join 与 EXISTS 不混算

```sql
-- subquery-contexts.txt:6，原文不人为补别名
SELECT id FROM t1 WHERE id IN (SELECT id FROM t2 WHERE id > 2);
-- 安全目标示意；去重内键而非外层投影
SELECT t1.id FROM t1 INNER JOIN
  (SELECT t2.id FROM t2 WHERE t2.id > 2 GROUP BY t2.id) mpa_keys
  ON t1.id=mpa_keys.id;
```

- 仅外层一表、投影外表直接列、整个 WHERE 是单列正向 IN，子查询单表单列，内层有 1–2 个 AND 连接的整数过滤（=、>、>=），无外部引用。两表不同，列与常量在域内，比较键同整数域。无别名或未限定名只在当前块有唯一基表且字典证明该列确实存在时接受；内层缺列可能解析成外层引用，必须拒绝，不凭同名猜测。生成物限定外层列，保留标签；拒绝保留别名冲突。
- 复用 MembershipJoin 的绑定、投影、内侧过滤和去重能力及 AutomaticShape.semiTarget；不复制固定回调中会放大重复的 JOIN。先过滤再按完整内键分组，再以普通等号回连，外层重复必须保留。仅在正向 WHERE 下，NULL/未命中均不通过，不能推广到投影、OR 或否定。拒绝 NOT IN、NOT EXISTS、标量、嵌套、LIMIT、聚合和多子查询。
- 本地 EXISTS 分支：仅 WHERE EXISTS (SELECT 1 ...)，内外不同别名、全限定列；按块 0/1 绑定 1–2 对同域普通等值相关键及 0–2 个内侧整数过滤，单键要求有过滤。允许等式反向；不允许复用键或额外外部引用。逐对保存键序，派生投影、GROUP BY 和 ON 必须用完整元组，禁止外层 DISTINCT。**不把正向 EXISTS 当作上游 sub2join 已改写**。
- [历史 28 条](../../../benchmarks/business-sql/acceptance/2026-12-12-subquery-reference/README.md)中固定回调曾有 12 条结果变化、10 条引用错误。它们是对照，不是部署目标。对外小内大、外大内小、高重复、有匹配索引/已有半连接分别观察，报告物化或临时表证据；未观察到写未知。不建成本模型、不凭计划形状宣称提速。两次计划无法对应时并列展示。

## 5. 分组：优先对齐 having，限制范围推理

```sql
-- 对应上游 226：原 WHERE 的 OR 不能被新 AND 改变优先级
SELECT state, COUNT(*) FROM Drivers WHERE col=1 OR col1=2
GROUP BY state HAVING state IN ('GA','TX') ORDER BY state;
SELECT state, COUNT(*) FROM Drivers WHERE (col=1 OR col1=2)
AND state IN ('GA','TX') GROUP BY state ORDER BY state;
```

- 直接对照 218/222/226：一表一个直接分组键、按原顺序投影键和 COUNT(*)，HAVING 只有该键的正向同型常量 IN；原 WHERE 无、单个整数等值或两个等值的 OR。用 GroupedHaving 的 exactText 证明，首版文本仅 VARCHAR、utf8mb4_0900_bin 且列、比较、分组与排序语义一致，常量限简单 ASCII 字符串。拒绝未知域、大小写/重音折叠、显式 COLLATE 或隐式类型转换。无别名仅限唯一单表直接列且无标签歧义。保持 COUNT(*) 标签，拒绝新增隐式别名。
- 保留原 ORDER BY 唯一分组键升序，使用现有 ordered 比较逐行核对，不允许退化成行袋比较；拒绝部分排序、排序别名和 LIMIT。无排序用带类型行袋。GroupedHaving.splice 必须将整个已有 WHERE 括起，验证 GROUP BY、顺序、留存谓词及列标签不变。
- 本地范围分支沿用 group2：1–3 个显式限定整数键、1–3 个带独立别名的 COUNT(*)、COUNT(整数列)、SUM(整数列)；WHERE 至多三个整数等式。HAVING 至多四个 AND 项，移动同一键的一个界或一对上下界（>、>=、<、<=），可有其他分组键等值，保留已投影 COUNT(*) 的单个 >= 门槛。禁止聚合下推、别名引用、OR、ROLLUP、表达式分组或排序。
- 仅用 BigInteger 校验域及直接冲突（如 >7 AND <8）。原样移动，不在 SQL 改端点；完全重复可跳过，已有同键等值与范围交叠、多个同侧界、多键范围或需部分冗余推导时保守跳过。**不做**通用区间求交、推导或谓词简化。键条件对组内行恒定，NULL 键比较 UNKNOWN；核对全 NULL 的 SUM、COUNT(col) 与 COUNT(*)、空集、精度和列标签。

## 6. 真库保护、报告及决策

|环节|约束|
|---|---|
|截止时间|沿用整批或单条命令 120 秒单调截止时间。服务端 max_execution_time=5000，现有 AutomaticComparison.run 的 JDBC 6 秒不是 5 秒硬限。新形态每次请求前以剩余时间和 5 秒的较小值约束；整秒 JDBC 不设 0，余量不足 1 秒不再发业务请求。元数据、计划和读取同受总截止时间约束；超时独立 cancel 和 abort，迟到连接关闭、不重试。旧路径不加请求。|
|资源|最多 8 列、单字段 256 字节、10000 行、总计 2 MiB。已知投影超列数先拒绝，按实际字段字节和总量复核，绝不比较截断结果。新形态 Top 10、--top 1–10，预热 1 对、正式交错 8 对，单模板 ≤18、整批 ≤180 次业务执行。辅助请求另列。|
|结果|每次结果对首个 Q0，比较标签、类型、精度、小数位、符号、NULL、值和重复数；需要排序时比较行序。错结果、警告、超限、签发或连接漂移立即停止该项。空集允许一致但不推荐。|
|计量|仅同会话、最新递增 EVENT_ID 和完整 SQL_TEXT 一致的 ROWS_EXAMINED、TIMER_WAIT。截断、同前缀或不可归属标 UNATTRIBUTED_COUNTERS，说明检查事件文本容量；不查找旧事件、不用前缀匹配或客户端时间替代、不补零。|
|计划|在受限输出白名单补充 path、queryBlock、access、indexRole（SELECTED/NONE/UNKNOWN）、estimatedRowsPerScan；块或键无法证明则未知。possible_keys 不等于已选。保留物化/临时表的可靠标记；不能配对时各自展示，不按数组序号相减、不分摊整句实测行数。|
|判断|沿用 OptimizationDecision.POLICY。完整、非空、结果一致，8 对至少 6 胜，服务端中位数同时降 ≥1 ms、≥10%，检查行中位数不增才可 RECOMMENDED。证据不足 INCONCLUSIVE，不达标 NO_GAIN；时间双阈值反向满足时单列明显回退，检查行增加另列。任何拒绝、错结果或不完整证据都无赢家。|
|可解释性|复用 findings、optimization、verification、detailCode；SOAR 名与本地规则分别显示。拒绝原因区分无授权、未绑定、域不明、多目标、生成物不符、无候选、无计量、无收益、回退；给固定下一步。文本/JSON 同一判断，公开仅码、位置、角色、数字及固定说明。私有报告排他创建、最小权限含完整 Q0/Q1，任何输出无密码、行值、原始异常或连接信息。|

## 7. 复杂度控制与完成定义

保留现有三层：已有规则匹配、受限生成与证明、共用测量和报告。不新增通用注册器、第二套解析器、公共 SDK 类型、专用执行器、估价器、重写组合搜索、跨库多表校验、写测或新依赖。三个新策略是上限，复用现有规则而非每个组合一个枚举。SOAR 对照只在验收侧运行，产品无需 Go、SOAR 二进制或网络。

完成须同时满足：三条重点规则固定输入有逐例结论，七个原文锚点及每版 ≥12 个新增结构模板均完整验证（每类 ≥3 个对应 SOAR 规则、≥1 个本地扩展，原例与变体分列），三版可复算、误推荐为零，原入口/性能/隐私无回退。未能证明安全则保留缺口，不用本地扩展、跳过数或新加样本填补。详见实施计划 T21–T26。
