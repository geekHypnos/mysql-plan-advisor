# MySQL Plan Advisor v0.5.0 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 增加受限 HAVING 下推、复合全序分页和多实值回放；由程序区分结果一致、计量完整及有收益。

**Architecture:** [详细设计与协议](../specs/2026-12-15-group-page-replay.md) 是验收依据。沿用单 AST、按形态准入、同快照实测与现有决策。三段均可独立提交；T10 最后接入，不先造通用规则引擎。

**Tech Stack:** Java 21、Maven Wrapper、JSQLParser、Jackson、JUnit 5、Testcontainers、Python 3，版本沿用 v0.4.0。

## 2026-12-15 本地实施结果

已完成 T8–T10，见[完整门禁、脱敏摘要和失败记录](../../../benchmarks/business-sql/acceptance/2026-12-15-group-page-v05/README.md)。未发布。T8/T9 共享打包真库夹具，分阶段调试后统一以全量干净构建验收；未把同一份测量重复算作两个独立试验。T10 的零连接、预算、阻塞取消及失败用例分布在 ReplayInputTest、ReplayComparisonTest、WorkloadDeadlineTest 等测试，真实拒绝见 GroupPageControls。无权与计数缺失分别用专用只读账户。纯冗余仅诊断，未提供可选清理预览。旧 SOAR 文件缺失，采用显式固定哈希重建方式，未替换默认哈希。

实施提交：T8 d5694f5、1c285be；T9 8b27852、d987096；T10 6863632、9b11192、3605165。合并及后续修复以 0f13b7a 为验收基线。最终 Java 单测 2011、Python 测试 128、真库 IT 36；新矩阵 16 个场景 × 3 个版本，两个形态的正向收益均已在两个入口复现。

## 执行约定

- 基线 3df55821fb05b4e0d8284600b91b7257e89c0f3c。仅在独立 mysql-plan-advisor 仓库操作，不提交父目录。先核对 v0.4 验收 JAR 的 SHA-256 为 375d20f87da51321386e8025955750949607034885fa69f759c5777167782190，独立保留，不上传。无旧包可做单测，但不可宣称增量对照通过。
- 下文 core、cli、workload 相对 src/main/java/advisor/，同名测试包相对 src/test/java/advisor/；mysql 为测试包。bench 指 benchmarks/business-sql/auto-optimize/。每节先写所列测试，执行节尾命令确认预期失败，再实现并重跑；检查 git diff --check、独立提交、勾选和记录实际结果。新类型及方法名为拟定接口。
- 任一新增 Kind 同步更新 cli/Main.java、WorkloadCommand.java 帮助和分发、core/AutomaticShape.java 的枚举、构造、准入、证明、候选及私有输出标记。保留旧参数、退出码和预算。需要改 SelectGuard 时用专用模式，不修改共享白名单放开其他入口。
- 三个交付点均可先筛选真库测试；最终必须独立目录串行打包和全量 IT。仅在确认挂载、虚拟盘与 Docker socket 均属于外盘 mysqlqa 后启动，缺任一条件就停止，不切默认引擎。禁止连接业务库。

- 控制复杂度：本轮只新增两个形态实现和一个回放输入读取器，按需增加包内方法；不为规则注册、调度、标签和评分引入新框架。先按设计 §6 采 v0.4.0 基线，T8、T9 各证实收益后再扩大范围。T10 不依赖新形态交付，可先用 join3。

## Review Focus

1. 重复与矛盾等值条件、分组键、聚合别名、原 WHERE、空集和 NULL 是否导致误移或结果类型改变？
2. 是否误把可用索引当覆盖索引？复合键是否完整、非空，两个 ORDER BY 和回表 ON 是否遗漏列或颠倒方向？
3. 批量入口是否绕过原样本授权？同 checksum 不同结构、非法第二样本能否在 JDBC 前阻断整组？
4. 组内超时、缺计数、结果不等和样本分歧是否被平均值掩盖？有无重复计算分母或泄漏嵌套私有数据？
5. 新形态是否真的经过打包 CLI、独立候选准入与三版本对照，而不只是单测或登记枚举？

## T8 多键分组与 HAVING（A07）

### T8a 固定样本，限定可移动项

- [x] 新增 bench/group-page-v05.sql 和 group-page-v05.tsv。TSV 列 id、shape、sourceSql、expectedBagOrOrder、expectedCode、oldShape、origin。固定 g_orders(tenant_id INT,state INT,active INT,amount INT)，插入 (7,1,1,10)、(7,1,1,NULL)、(7,1,0,99)、(7,NULL,1,NULL) 两行、(8,1,1,8)、(NULL,1,1,20)。使用设计 §3 原文仅将 orders 换为 g_orders，预期 (7,1,2,10)、(7,NULL,2,NULL)。额外准备空表和选择条件无匹配样本。
- [x] 新增 core/GroupPushTest.java：断言移动项精确回指 o.tenant_id=7；保留 COUNT(*)>=2。覆盖无 WHERE、全部移走、两项移走、可空键、COUNT(col)、负数字面量拒绝、越界整数、第四键、分组序号、OR、ROLLUP、别名冲突、非分组列、DISTINCT、子查询。旧 group 对新增多键例继续拒绝。
- [x] 在 GroupPushTest 加同列同值、同列异值、WHERE 自相矛盾、HAVING 重复与混合项、同名不同实例及整数边界。相同条件只保留一份；纯冗余只给清理预览；冲突返回 GROUP_FILTER_CONFLICT 和两处 span，无可执行目标。混合例 WHERE k=7、HAVING k=7 AND j=3 AND COUNT(*)>=2 只追加 j=3，保留 COUNT 条件。实际 SQL 用限定列名。
- [x] 新增 core/GroupPush.java，包内 match(ParsedQuery) 返回不可变的键、聚合、移动项及保留项事实；复用 GroupedHaving.java 的合取分解和定位，必要时只提取纯函数。用 ColumnResolver.java 的绑定检查输入列来源，不能按列名字符串猜测。独立解析测试不访问连接，不导出 JSQLParser 类型。
- [x] 验证：./mvnw -o -Dtest=GroupPushTest,GroupedHavingTest,ColumnResolverTest,AutomaticShapeTest test。提交受限匹配及语料。

### T8b 接通证明、生成、双入口

- [x] 扩展 GroupPushTest；新增 cli/GroupPageCliTest.java。断言旧 group 输出不变；group2 两入口产生同一私有 SQL、规则和原文位置。对错误目标注入去掉剩余 HAVING、替换聚合、改标签；调用 explainGenerated 时抛断言的 JDBC 替身不得被访问。测试私有文件已存在时零执行。
- [x] GroupPush.prove(CreateTable) 按设计 §3 核对整数域、聚合及标签；按绑定列与精确整数建立局部等值表，先判冲突再去重。GroupPush.build() 只做已核准的片段迁移和括号处理。不能把未核验的 preview 当候选。把 proof 和 edit 接入 AutomaticShape、MysqlAdvisor.PreparedAnalysis、OptimizationCandidates；普通 EXPLAIN 的原文和目标均走受限解析，诊断复用 edit，不重匹配。保留 GROUP_KEYS_HAVING_PUSH 和细分跳过码。
- [x] 新增 mysql/GroupPageControls.java，由 mysql/AutoOptimizeIT.packagedAutomatic 调用，CompatibilityIT 复用。独立临时 schema、夹具管理员与只读账号分离。对比原文、目标和固定预期；检查 SUM 全 NULL、COUNT(NULL 列) 为 0、空集零行、标签精度、重复数、8 对计量及无收益对照。空结果验证 EMPTY_RESULT 且不推荐。故意损坏目标仅供测试，必须无赢家。
- [x] 验证：./mvnw -o -Dtest=GroupPushTest,GroupPageCliTest,AutomaticShapeTest,AutomaticTrialsTest,OptimizationDecisionTest test；执行末尾“阶段真库命令”。提交可独立运行的 group2。

## T9 复合有序分页（A08）

### T9a 证明完整全序

- [x] 新增 core/CompositePageTest.java。固定 PRIMARY KEY(tenant_id,id)，排序 created_seq DESC,tenant_id ASC,id DESC 通过，删任一定位列拒绝。另测复合 UNIQUE、单列唯一键加非唯一前导列、键序与排序不同、可空 UNIQUE、只有普通索引、前缀/函数索引、重复排序列、未限定列、内部别名冲突及表达式排序。
- [x] 新增 core/CompositePage.java，match(ParsedQuery) 保留每列绑定、方向、位置和 LIMIT；prove(CreateTable) 返回定位键或明确拒绝。复用 TableUniqueness.keys，仅使用可逐列证明的完整键。禁止把多条索引拼成唯一键；多个候选按设计 §4 固定排序，不以 EXPLAIN 选键代替唯一性。
- [x] 覆盖 offset 0、999、1000、10000000、10000001，size 0、1、10000、10001 和超过 long 的字面量；检查先按原始十进制验证再窄化。仅显式 LIMIT offset,size，其他写法解释跳过。旧 page 保持原范围。
- [x] 验证：./mvnw -o -Dtest=CompositePageTest,AutomaticShapeTest,UniqueIndexSyntaxTest test。提交排序和定位键证明。

### T9b 生成延迟回表并逐行验证

- [x] 扩展 bench/group-page-v05.sql、TSV 与 GroupPageControls。p_orders(tenant_id INT NOT NULL,id INT NOT NULL,created_seq INT NOT NULL,payload VARCHAR(32),PRIMARY KEY(tenant_id,id))，用 n=0..1024 生成 (n%2,n DIV 2,n DIV 10,可重复短字符串)。独立按 (-created_seq,tenant_id,-id) 计算预期，不以数据库原文结果当唯一预期。offset 1000/1020/1025、size 20 分别 20/5/0 行；另测排序列未投影、同 id 跨租户及可见值完全重复。
- [x] CompositePageTest 和 GroupPageCliTest 注入覆盖、只有 possible_keys、访问类型 index 但缺覆盖证据、前缀、非覆盖宽行、额外排序、无排序索引、字段缺失。CompositePage 在原文计划已读、签发前复用计划和列元数据；仅设计 §4 证据充分时返回 ALREADY_COVERED，断言一次原计划、零候选计划、零业务执行、模板仍在分母。其余安全场景允许实测，缺唯一性仍拒绝。
- [x] CompositePage.build() 构造完整定位键、两份排序、全部回表等值边及唯一内层 LIMIT。AutomaticShape.ordered() 识别 page2；复用 GroupedYearComparison.projectedRows(r,true)。GroupPageCliTest 两入口核对 COMPOSITE_DEFERRED_PAGE、证据、TYPED_ORDERED_ROWS，公开输出不含值，私有 SQL 能单独运行。
- [x] 单测篡改目标丢键、排序、方向或重复 LIMIT 必须在 EXPLAIN 前拒绝。真库测试内注入错误回表和逆序目标：一例增行，一例多重集相同但顺序不同，均 RESULT_MISMATCH、winner=null。首屏只审核并核对 PAGE_LIMIT_OUT_OF_RANGE。
- [x] 验证：./mvnw -o -Dtest=CompositePageTest,GroupPageCliTest,BusinessShapeTest,AutomaticTrialsTest test；执行阶段真库命令。提交可独立运行的 page2。

## T10 最小双样本回放（A01–04、A10）

### T10a 一套授权和结构检查

- [x] 新增 cli/ReplayInputTest.java、core/ReplayShapeTest.java。S1 取原例，文件只传 S2。测重复 JSON 键、未知字段、版本、尾随内容、1 MiB+1、6 个模板、未知 checksum、命令组合非法及内嵌目标信息，整批零连接。S2 缺失、两份摘要之一错误、目标库不符、含 ?、不同结构、仅空白不同或仅数字前导零不同，整组零连接且其他组可继续。无开关保持原单例。
- [x] cli/ReplayInput.java 严格读取设计 §5 的 version 和 templates；WorkloadTarget.Attestation 增加可选 secondSha256，保留旧构造和 JSON。抽取已有样本准入为一个函数，两条实值按同一可信来源、会话约束和原始字节摘要核对。禁止第二授权表、从同一输入自签或插值。WorkloadCommand.java 显式控制开关；先按原始摘要排名，最多前 5，缺失不向后补。
- [x] core/AutomaticShape.java 从原 AST 取得允许槽及其类型，MysqlAdvisor.PreparedAnalysis 提供受控结构比较。只改允许值通过；Orders/orders、别名大小写、换 JOIN 角色、列、聚合阈值、排序方向、页长、槽数或数字改字符串均拒绝。断言未直接比较大写化 tokens、未二次解析原文。模板内两条语法与授权全通过才可建连，元数据证明均完成才可执行。
- [x] 验证：./mvnw -o -Dtest=ReplayInputTest,ReplayShapeTest,WorkloadOnlineCliTest,AutoOptimizeCliTest test。提交输入与授权门禁。

### T10b 同快照与资源预算

- [x] 新增 cli/ReplayComparisonTest.java，记录 JDBC 事件。两样本一次 START、一次 ROLLBACK、一个连接，每样本独立原文和候选各 9 次。不同模板新连接。第二样本不得复用第一条的候选、结果或事件计数。记录顺序、业务次数与全部 JDBC 请求，禁止为计数额外发 SQL。
- [x] 从 cli/AutomaticComparison.run 提取 compareInSnapshot，旧入口仍独立管理事务。WorkloadOnline.java 按模板复用 WorkloadDeadline，截止时间为 min(整批开始+120s,模板开始+24s)。复用 AutomaticTrials，无并发调度。每 SELECT 上限 5 秒；开始样本前检查至少剩 5 秒及 18 次额度，每次业务提交前扣次、每轮复核时限。不得省略预热或缩减轮次。
- [x] 用可控时钟测 5 秒边界、模板 36 次、全批 180 次、剩 17 次不足启动、超时 cancel 阻塞、第二组缺权限、缺计数、警告、结果超限、错结果。确认零重试、超时独立废弃、其他模板按剩余时间继续。原文计划、日期探测和计数请求单列；新预算不作用于旧命令。
- [x] 验证：./mvnw -o -Dtest=ReplayComparisonTest,AutomaticTrialsTest,WorkloadDeadlineTest,VerifyLifecycleTest,AutoOptimizeCliTest test。提交受限回放。

### T10c 样本判定与公开报告

- [x] 新增 cli/ReplayReportTest.java。按设计 §5 注入双收益、一快一慢、仅检查行上升、0.201→0.203 ms 抖动、空结果、部分缺计数、冲突跳过、错结果。以 10→11 ms 且 6/8 对更慢为回退边界，另测仅 5 对、仅 9%、仅 0.9 ms 不报明确回退。验证结果不等优先、完整样本回退不被另一项缺测隐藏、模板始终无全局赢家。
- [x] 扩展 workload/OptimizationCoverageTest.java：70/20/10 秒、Top 2，首模板两条都完整则计 1/3 和 70/100 秒；少一条计量则 0/3 和 0/100，已完成样本仍保留。第二模板缺组、第三未选。无组、超过回放上限、已授权但未运行都在分母，零分母比例 null。
- [x] 在 cli/AutomaticReport.java 复用 OptimizationDecision、OptimizationCoverage，单独汇总 ALL_SAMPLED_GAIN 和缺口，不跨样本比较绝对耗时、不做标签强制分层或业务加权。WorkloadCommand 对新报告按白名单输出，文本与 JSON 共用。嵌套私有字段和新增未知字段放唯一哨兵，核对 stdout、stderr、异常、中间失败与私有文件冲突；私有文件独占创建，样本 span 分别回指原文。
- [x] 验证：./mvnw -o -Dtest=ReplayReportTest,ReplayComparisonTest,OptimizationCoverageTest,OptimizationDecisionTest,WorkloadOnlineCliTest test。提交报告和回归保护。

### T10d 独立验收和发布检查（T8、T9 也分别运行对应子集）

- [x] mysql/GroupPageControls 扩展双样本、无权、缺计数、同名临时表、浅页拒绝。独立测试管理员用固定种子生成 §6 四类数据，外盘按需单组创建和释放，不保留大表或原始日志。每版均跑两个打包入口、回放和负控，未授权业务效果为 UNKNOWN。
- [x] bench/group-page-v05.tsv 增加场景、规模、分布和预期机理。T8 分别测有索引的高筛选键、优化器已下推或小表、低筛选且访问路径变差；T9 测宽行排序索引深页、窄行无明显收益、额外排序与回表导致劣化。另设覆盖跳过负控。确定性注入三类指标校验决策；实测不符合预期如实列出，不删样、不硬编码赢家。每条规则至少在一个目标版本有一组对照独立两次达标才开放，未达标只交付诊断并更新支持清单。
- [x] 在现有测试及 bench 下新增最小基准脚本 tool-overhead.py，输入两版 JAR 和固定旧语料；AST 及单条耗时用包内测试计时（不含 JVM 启动），批处理与峰值内存按同一进程口径记录，JDBC 由测试连接计数。预热、交替 5 轮，统计 §6 指标、旧规则覆盖差异和每模板请求数；超线复跑并定位，不为此增加常驻监控服务。
- [x] 先写 benchmarks/business-sql/test_group_page_coverage.py，添加缺版本、重复 id、错 JAR、错顺序、错 winner、泄漏二级私有字段、漏样本、漏模板和计量不全反例。新增 bench/collect_group_page.py，历史矩阵沿用 collect.verify；新矩阵额外重算空结果禁推、覆盖跳过和双样本结论，按 id、版本、构建哈希和夹具摘要校验结果、路径、8 对读数、胜次及决策。不可把旧版不认识新参数算新增能力；回放旧版按单例逐条核对，不宣称旧版有组级结论。
- [x] 历史 23 例与 40 例门禁仍分别运行。旧 40 例需原 MPA_V03_JAR，新增对照用独立 MPA_V04_JAR，两者按归档哈希检查。保持 AutoOptimizeIT 与 CompatibilityIT 复用路径，18 套件 36 项之外必须另核对新 TSV 的全部 id 和样本。新实验输出至 target/group-page-v05，不覆盖历史证据。
- [x] 完整执行下列命令。任一失败不发布，修复后新建隔离构建目录从头跑，严禁在同一 target 并行编译。逐条核对 §6 收益门槛与工具开销；历史收益不得代替新规则实测。
- [x] 更新 README、docs/optimization-backlog.md、benchmarks/business-sql/acceptance/下实际日期的独立验收目录，记录源码提交、JAR SHA-256、已通过/失败/未测及回退步骤。仅提交源码、测试、文档和脱敏摘要；正式发布单独确认。

## 命令（从独立仓库根目录执行）

阶段真库命令（确认专用引擎后）：

    ./mvnw -o package
    ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify -Dit.test=AutoOptimizeIT,CompatibilityIT

完整门禁（同一构建，已配置专用引擎、临时数据目录、固定 MPA_SOAR_ORACLE 和上述两份归档 JAR）：

    ./mvnw -o package
    python3 -m unittest discover -s benchmarks/business-sql
    python3 -m unittest discover -s benchmarks/business-sql/parity
    ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
    python3 benchmarks/business-sql/operations/evidence.py
    python3 benchmarks/business-sql/auto-optimize/tool-overhead.py --baseline "$MPA_V04_JAR" --candidate target/mysql-plan-advisor-0.1-SNAPSHOT.jar --output target/tool-overhead-v05.json
    python3 benchmarks/business-sql/auto-optimize/collect_business.py --runs target/business-v04 --output target/business-v04-summary.json
    python3 benchmarks/business-sql/auto-optimize/collect_group_page.py --runs target/group-page-v05 --output target/group-page-v05-summary.json
