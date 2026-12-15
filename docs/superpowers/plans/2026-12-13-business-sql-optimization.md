# 业务 SQL 自动优化 v0.4.0 Implementation Plan

[v0.4.0 三版本验收](../../../benchmarks/business-sql/acceptance/2026-12-13-business-v04/README.md)：受限形态已通过本地验收，[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.4.0)。

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让三表内连接、自连接、外连接保留侧日期过滤和简单相关 EXISTS 从只诊断进入受限实测，程序自行解释结果。

**Architecture:** 基于 v0.3.0 的既有 AST、查询块列绑定、形态准入、候选生成与双计划计量。先完成一条可交付的三表路径，再逐个增加形态，不重写调优引擎。

**Tech Stack:** Java 21、Maven Wrapper、JSQLParser、JUnit 5、Testcontainers、Python 3。沿用仓库锁定版本。

**Spec:** [设计、样本口径与后续路线图](../specs/2026-12-13-business-sql-optimization.md)

## Global Constraints

- 从 v0.3.0（eb81766）独立项目根目录执行；不能将父目录的其他项目纳入 Git。每项先写失败测试，再实现，再运行同一命令至零失败，检查差异后独立提交。本文未勾选项均未实施。
- 新形态只在显式 auto-optimize + auto-shape 下运行；源 SQL 至多 10000 个 Java 字符、512 个 token、1–8 个直接投影。保留旧参数、退出码、报告字段、最多 3 个候选及全部隔离防护。
- 只读一致性快照、一次预热、8 对轮次、至少 6 胜、至少 10% 且 1 ms、检查行数不增、候选分离门槛 5%。不可降低门槛换取推荐。测试必须包含不推荐。
- 不改历史归档和旧 23 例的分母。只在已确认外盘专用 mysqlqa 使用临时容器；不切默认 Docker，不连接业务库，不上传 JAR、私有样本和连接配置。

## Review Focus

1. ON 中提前使用下一张表的别名，必须在 JDBC 前拒绝（T1、T2）。
2. 同表多实例被物理表去重吞掉，必须保留逻辑角色并拒绝错误目标（T3）。
3. RIGHT JOIN 校验错日期表，或把补 NULL 行过滤掉（T4）。
4. EXISTS 因内键重复造成外层增行，或因外层 DISTINCT 丢行（T5）。
5. 批量某项超时、缺权限或结果错误后仍被推荐或掉出分母（T6、T7）。

## 文件与接口

路径缩写：core、cli 分别是 src/main/java/advisor 下同名目录；测试对应 src/test/java/advisor。下列新增签名是实施建议，不是当前 API。

|位置|职责|
|---|---|
|core/AutomaticShape.java|继续提供 parse、proven、confirm、alternatives、proofFailure；按任务逐次增加 Kind 和私有形态方法。新增 public String dateTable()，仅 dateColumn() 非空时使用|
|core/QueryScope.java、ColumnResolver.java、TableUniqueness.java|复用可见性、归属和整数域。只在测试证明现有能力不足时扩充，不平行维护一套解析器|
|core/MysqlAdvisor.java、SqlRules.java、SqlRewriter.java|PreparedAnalysis 复用匹配；仅在需要透传已有事实或完善候选校验时调整|
|cli/AutomaticComparison.java、AutomaticReport.java、Main.java、WorkloadCommand.java、WorkloadOnline.java|选择日期归属表、接通形态、拒绝原因和两入口报告；复用 AutomaticTrials 与 OptimizationDecision|
|benchmarks/business-sql/auto-optimize/|新增 business-v04.tsv、business-v04.sql、collect_business.py；不向旧 extended.tsv 混入新分母|
|测试|扩展 AutomaticShapeTest、QueryScopeTest、ColumnResolverTest、AutoOptimizeCliTest、AutoOptimizeIT；新增 BusinessShapeTest、BusinessShapeCliTest、test_business_coverage.py|

## M1：冻结基线，先打通三表路径

### T0 基线和样本（A10）

- [x] 在 business-v04.sql 建临时夹具：orders(id 主键, state, created_at DATETIME(6))、tags(k, region_id)、regions(id 主键)、staff(id 主键, manager_id, created_at DATETIME(6))。连接键用有符号 INT；orders 和 staff 的日期建普通索引。数据只由测试管理员写入。
- [x] 固定数据：orders 的 (id,state) 为 (1,10)、(2,10)、(3,20)、(4,NULL)、(5,10)、(6,30)；1–4 在 2024-02-29，分别含零点、最后一微秒和两个正午；5 在次日零点，6 日期为 NULL。tags 为 (10,1)、(10,1)、(20,2)、(NULL,1)；regions 为 1、2；staff 为 (1,NULL)、(2,1)、(3,1)、(4,1)，前三个在当天、第四个在次日。
- [x] TSV 每行固定 id、形态、原文、预期结果多重集或拒绝码、来源及参数类别。重复 id 拒收；新夹具标为合成，不能反推真实覆盖率。纳入 T2–T5 的 5 个成功原型和全部反例。以 v0.3.0 原有 join、semi 对应入口回放，不把“旧版不认识新参数”算成 SQL 能力提升。历史未支持的只记录旧版真实拒绝原因。
- [x] 新增测试于 benchmarks/business-sql/test_business_coverage.py；验证 3 个模板各占 70、20、10 秒，Top 2 仅首个完成计量，则 assertEqual(measuredTemplates, 1)、assertEqual(importedTemplates, 3)、assertEqual(measuredSeconds, 70)、assertEqual(importedSeconds, 100)，同一模板两候选不重复计，零分母返回 None。实现 collect_business.py 的 summarize(items: list[dict]) -> dict。输入必须含全量排名与未选记录；用 Decimal 计算。
- [x] 运行 python3 -m unittest discover -s benchmarks/business-sql -p test_business_coverage.py；核对语料哈希、Top N 外和拒绝记录均可回指。

### T1 逻辑实例与列归属（A05）

- [x] 在 QueryScopeTest、ColumnResolverTest 加正反例：第二个 ON 可以引用已加入的 a 或 b，第一个 ON 不能引用 c；未知别名、无前缀列、别名只差大小写、内层遮蔽均不进入新形态。通用离线审核规范不变。
- [x] AutomaticShape 内部按需添加私有记录 Relation(int blockId, String alias, String table) 与 Edge(Relation from, String fromColumn, Relation to, String toColumn)。对新形态保留实例顺序和连接边，DDL 读取仍按物理表名汇总。优先沿用已有绑定对象；不得暴露 JSQLParser 类型为 SDK 公共接口。
- [x] 增加 dateTable()，旧形态返回原日期所有者；AutomaticComparison.run 调用 validDates 时使用 dateTable() 而非固定 extension.table()。无日期不发日期探测。
- [x] 执行 ./mvnw -o -Dtest=QueryScopeTest,ColumnResolverTest,AutomaticShapeTest,BorrowedConnectionTest test。旧 join 仍须拒绝外连接，旧 semi 仍须拒绝相关查询。

### T2 三表 INNER JOIN（A05，首个可单独验收的增量）

- [x] BusinessShapeTest.threeTableDate() 使用下列原文；先验证旧 join 拒绝，后验证新 join3 通过。期望投影多重集为 (1,1)×2、(2,1)×2、(3,2)×1。

    SELECT a.id,c.id FROM orders a INNER JOIN tags b ON a.state=b.k
    INNER JOIN regions c ON b.region_id=c.id WHERE DATE(a.created_at)='2024-02-29'

- [x] 增加 Kind.join3、private void join3(PlainSelect q)。在 AutomaticShape 构造函数同步更新别名要求、允许 JOIN 的分支和 switch；T3–T5 加新值时同样更新，exists 只允许子查询、不允许原文外层 JOIN。每条边必须从可见关系连到本次新增关系，接受等号反向；逐边查类型、符号与实际列。保留前述 ON 可见性反例，补混合符号、第三表视图、缺 DDL、断边、跨库、隐式逗号、第四表、两个日期谓词反例。
- [x] 使用原 DATE 匹配生成一条 C1；assertEquals("DATE_EQ_TO_RANGE", edit.rule())。断言仅 WHERE 原片段替换为从 2024-02-29（含）到 2024-03-01（不含）的范围，两个 ON 文本、别名、投影次序不变。原文 span 必须精确回指日期谓词。
- [x] 运行 ./mvnw -o -Dtest=BusinessShapeTest,AutomaticShapeTest,OptimizationCandidatesTest test。按 T6、T7 先跑 join3 子集（仅开发期可筛选，最终门禁禁止筛选）；通过后再扩展，不以子集替代最后验收。

## M2：逐个开放其他形态

### T3 内自连接（A05）

- [x] BusinessShapeTest.selfKeepsBothRoles()：SELECT e.id,m.id FROM staff e INNER JOIN staff m ON e.manager_id=m.id WHERE DATE(e.created_at)='2024-02-29'。期望 (2,1)、(3,1)；assertEquals("staff", shape.dateTable())。
- [x] 增加 Kind.self、private void self(PlainSelect q)。仅这一分支容许同物理表重复引用，不删除现有 register 的全局保护；两实例独立绑定、合并取列证明。原文/候选比较实例和边，不只比较 physicalTables()。
- [x] 测别名被合并、引用错角色、生成 SQL 丢 JOIN、临时同名表遮蔽、manager_id 为 NULL。不合规原文离线拒绝，表身份不确定拒绝实测。执行 ./mvnw -o -Dtest=BusinessShapeTest,AutomaticShapeTest,ColumnResolverTest test。

### T4 LEFT 与 RIGHT 保留侧（A05）

- [x] BusinessShapeTest.outerUsesPreservedDateOwner()：SELECT a.id,b.k FROM orders a LEFT JOIN tags b ON a.state=b.k WHERE DATE(a.created_at)='2024-02-29' 以及交换表顺序后的 RIGHT JOIN。两例均保留 6 行，含 (4,NULL)，assertEquals("orders", shape.dateTable())。
- [x] 增加 Kind.outer、private void outer(PlainSelect q)。确认唯一外连接和保留侧，只替换该侧 WHERE 日期等值。补 NULL 侧条件、日期在 ON、OR、混合方向、多重外连接、USING/NATURAL 全部拒绝；不得把 LEFT 改 INNER 或把 RIGHT 重排为 LEFT。
- [x] 在测试中让两边都有同名日期列，仅保留侧含异常日期时必须拒绝；SQL 模式不允许构造非法日期时用 JDBC 替身验证探测 SQL 的物理表并断言没有执行候选。执行 ./mvnw -o -Dtest=BusinessShapeTest,AutomaticShapeTest,AutoOptimizeCliTest test。

### T5 相关 EXISTS（A06）

- [x] BusinessShapeTest.existsRemovesInnerDuplicatesOnly() 使用设计示例，结果 id 为 1、2、3、5；投影换成 a.state 后为 10×3、20×1。另测空内表、全 NULL、内外键相反书写顺序。
- [x] 增加 Kind.exists、private void exists(PlainSelect q)，记录唯一跨块等值边。沿用 semi 的去重构造，规则名 POSITIVE_EXISTS_SEMIJOIN；用实际 EXISTS 谓词 span 和外层块编号，不用整句位置代替。投影、表身份、去重键和关联边须重新核对。
- [x] 拒绝 NOT EXISTS、NOT IN、内层 SELECT *、多个相关条件、非等值、额外过滤、聚合、LIMIT、同名遮蔽、mpa_keys 冲突及混合类型。故意去掉 GROUP BY 的候选仅在测试内注入，断言 RESULT_MISMATCH 且 winner 为 null。
- [x] 执行 ./mvnw -o -Dtest=BusinessShapeTest,AutomaticShapeTest,QueryScopeTest,ColumnResolverTest test。

## M3：统一输出和发布

### T6 两入口与错误边界（A01–04）

- [x] 每增加一个 Kind 同步 Main、WorkloadCommand 帮助及分发，检查 WorkloadOnline 不会把未识别类型降级为 rows。SDK 调用保持 prepareAutomatic(String, AnalyzeOptions, AutomaticShape.Kind) 不变。
- [x] BusinessShapeCliTest.sameEvidenceAcrossEntrances() 向单条和批量注入相同元数据、结果及计量，核对候选、规则、证据位置、决策和原因一致。独立真库计时只要求各自符合门槛，不强求耗时或 winner 相同。
- [x] 复用现有 SOURCE_OUTSIDE_COMPARE_SHAPE、SHAPE_PROOF_MISSING 等主码，增加稳定的可选 detailCode，区分 ALIAS_NOT_VISIBLE、COLUMN_NOT_BOUND、KEY_DOMAIN_MISMATCH、DATE_OWNER_UNPROVEN、CORRELATION_UNSUPPORTED；文本解释具体改进条件，不能回显私有 SQL。旧消费者仍可只看主码。
- [x] 覆盖含 ?、注释、多分号、锁和未授权目标。对语法拒绝用会抛断言的连接工厂，验证零 JDBC；对缺元数据验证零业务执行。对缺计数、结果超限、超时取消阻塞、部分批次失败，验证无错误推荐、无重试、保留其他条目和原分母。公开文本、JSON、异常和私有文件覆盖失败都不得泄露原文或参数。
- [x] 执行 ./mvnw -o -Dtest=BusinessShapeCliTest,AutoOptimizeCliTest,AutomaticTrialsTest,VerifyLifecycleTest,WorkloadDeadlineTest,OptimizationDecisionTest test。

### T7 真库与验收（A10）

- [x] 扩展 AutoOptimizeIT.packagedAutomatic(String version) 内的独立夹具步骤，复用 CompatibilityIT 对同一方法的调用。新增结果放独立子目录，不修改旧 extended.tsv、collect.py 的 23 例断言。新增表与旧夹具同名时用单独临时 schema 和独立只读授权，不能复用旧表或扩大到全库权限。
- [x] 先跑 ./mvnw -o package，分别运行 python3 -m unittest discover -s benchmarks/business-sql 和 python3 -m unittest discover -s benchmarks/business-sql/parity。确认外盘挂载、虚拟磁盘、Docker socket、三版镜像和固定 SOAR 参照；失败停止，不回退默认实例。
- [x] 运行 ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify，接着 python3 benchmarks/business-sql/operations/evidence.py。保留 18 套件 36 项及旧对照；新用例另按 TSV id 核对，不能只看 Maven 测试总数。若另建套件，同步扩展证据脚本的套件与用例清单，不能删除原检查。
- [x] collect_business.py 增加命令行 --runs target/business-v04 --output target/business-v04-summary.json。逐版本核对同一 JAR 哈希、夹具摘要、所有 id、两侧计划与路径、8 对实际指标、结果多重集及决策重算。至少 5 个正例 × 3 版本均能比较，所有反例按预期拒绝；至少一条已知收益对照和一条无收益对照，不能要求新形态一定变快。缺任一版本、错结果、误推荐、跳过或私密字段泄露均失败。
- [x] 发布前更新缺口台账、README 和新日期验收目录，保留失败原因和未实现项。仅提交脱敏源码、测试、文档及报告，记录提交号和 JAR SHA-256，禁止上传 JAR。发布需单独确认。

## 后续排期，不与 v0.4.0 捆绑

|里程碑|可独立检查的任务|进入下一阶段的条件|
|---|---|---|
|v0.5.0|T8 分组与 HAVING；T9 复合有序分页；T10 多参数分层回放|分组结果、类型和页内次序逐例一致；热点和冷门参数分列，存在回归不做全局推荐|
|v0.6.0|T11 归并索引；T12 克隆四格与写压测；T13 补 8.4.4 实建|报告键覆盖、读写成本和空间；管理员只能操作一次性克隆|
|v0.7.0|T14 索引差异逐项台账；T15 改写行为对照；T16 Percona 新输入格式|每项有版本、正反例、差异原因及证据；禁止把预览算执行、缺时延算零|
|v0.8.0|T17 授权七天样本；T18 参数与负载权重；T19 前后窗口归因|通过双分母对账；样本或快照不足时仅交付观察值和缺口|
|v1.0.0|T20 实例角色与密钥；T21 告警投递与恢复；T22 发布及回退演练|有真实部署需求再启动；越权、撤权、重试、静默及停用测试通过|

后续里程碑各自开工前，根据上一版实测和失败样本再拆文件级任务，不提前实现新平台。
