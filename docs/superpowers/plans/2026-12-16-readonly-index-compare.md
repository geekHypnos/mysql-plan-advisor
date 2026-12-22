# v0.6.1 实施计划：单条 SQL 双库只读对照

2026-12-16 · 按第二轮审核意见修订，执行结果见文末。[设计与验收口径](../specs/2026-12-16-readonly-index-compare.md)

目标：同一隔离实例、两个 schema、同一只读身份、一个新增普通索引。支持 rows、group2，直接给出本次结果级比较，不证明全表相同或索引因果。取消强制全列核对及关联规模门槛；不加全表校验开关、调度服务、批量、多表、新 SDK 或写测试。严格数据核对留待 v0.6.2 评估。

基线 9284ba1（发布标签 v0.6.0 后的双语文档）。在项目独立 Git 检出目录实施，不能提交父目录。下文 cli、core 为 src/main/java/advisor 下的包，测试同名包及 src/test/java/advisor/mysql；B=benchmarks/business-sql。Java 21+、JUnit 5、现有 Jackson、Connector/J 和 Testcontainers，无新运行时依赖。新增文件名为建议，优先复用现有方法。

每项先写失败测试，确认失败原因，完成最小实现，跑聚焦测试、git diff --check，独立提交并记录结果。T15→T16→T17→T18→T19→T20；T19 前不开放未完成命令。不得在同一 target 并行执行 Maven。命令本身不作为通过证据；以对应验收记录为准。

## T15 复用判定逻辑，不改变旧路径

- [x] 在 cli/IndexMatrixTest 增加两格、四格、边缺失、无选键仍回退、相反顺序、同名索引、空集、结果不等测试。固定 100/10/95/11、100/98/8/9、100/95/90/5 三组示例及 1 ms、10%、5/8 和 6/8 边界。跨库边不得出现 wins。
- [x] 提取测试侧 cli/IndexMatrix 的逐边判定到产品同包，复用 OptimizationDecision.POLICY 和中位数算法，保留旧合成汇总及历史输出。双库新增轻量汇总函数，不复制整套判定器；A/C 只报 AC，不能声明 INDEX_ONLY。
- [x] 建立依赖测试：100/30/88/2 与 100/31/99/2，AC 冲突但 AD、BD、CD 达标应得 COMBINED_GAIN + PARTIAL + uncertainEdges=[AC]；A 格缺一次计数须同时阻断 AB、AC、AD，其他格对称；仅边冲突时不污染其他边。逐项移除 AD、BD、CD，不得报联合收益。未选键、只降行数、只降耗时、双轮回退、空集分别断言。结果不等或全局中止覆盖所有局部收益。
- [x] 从 AutomaticComparison.planInSnapshot 提取可复用的只读证明/签发步骤；无候选时保留 Q0 的独立准入状态。原单库无候选仍不执行。比较前后默认 JSON、SQL 请求序列和退出码。

验证：`./mvnw -o -Dtest=IndexMatrixTest,AutomaticTrialsTest,WorkloadCompareTest test`。提交 T15。

## T16 双目标准入与资源回收

- [x] 新建 cli/DualIndexComparisonTest，用注入的 Main.Connector 与代理连接记录连接、语句和关闭顺序。测试仅一行密码、缺一参数、旧全列授权参数被拒绝、同名大小写变体、额外 JDBC 参数、目标注入、非 rows/group2、rows 星号、多语句、问号、隐式跨库、锁、超长 SQL 和非法输出路径。参数错误零连接。
- [x] 新建包内 DualIndexComparison，先实现独立可测入口和配置校验，不改 Main 的默认分支。校验 K0 纯 URL，仅替换最后的 schema，K1 不接受第二 URL。每轮两个物理连接，WorkloadOnline.target 两侧分别调用；补校验实例 UUID、确切版本、账户、角色、库名、不同连接 ID、会话及事务选项。任一失败零业务 SELECT，拒绝时不可回落到单库 compare。
- [x] 扩展 WorkloadDeadlineTest，先测第二连接打不开、晚到连接、阻塞 cancel、读取中断、回滚失败和任务超时后迟到结果。按设计 §5 共享一次绝对截止时间和两份独立连接回收；不改变原单连接路径。测试两轮连接关闭后再开下一轮；不得并发跑样本。对每条发出的 SQL 核对类型与预算，不仅检查结果。
- [x] 明确允许的固定会话、事务、元数据、必要的形态安全证明、EXPLAIN、计数与获准 SELECT；验证无 USE、DDL、DML、写权限提升、隐式重连、额外全列扫描、校验和、全表计数或自动重试。

验证：`./mvnw -o -Dtest=DualIndexComparisonTest,WorkloadDeadlineTest,BorrowedConnectionTest test`。提交 T16。

## T17 可比性：结构差异与结果一致，不做全表摘要

- [x] 新建 cli/CloneChecks 和 CloneChecksTest。先实现纯表结构/索引差异判断，复用现有 SHOW CREATE 与索引元数据处理，缺字段即拒绝，无法证明时 SCHEMA_COMPARISON_UNSUPPORTED，不新建完整 DDL 解析器。覆盖仅 AUTO_INCREMENT 下一值不同、注释含伪索引、列序/精度/排序规则漂移、索引替换/改名/前缀/倒序/不可见/表达式/唯一、同名多表、已有覆盖、零键及多键。断言恰好移除一个期望定义才能通过。
- [x] 先固定持久基表定义，识别视图、临时遮蔽、元数据不全、受限列权限、跨轮 DDL 与会话漂移。核对结构只读元数据，未通过不得执行用户 SQL。覆盖 100001 行以上、33 列以上、无主键、复合主键、无关 JSON/TEXT 列：满足既有准入时不能仅因此拒绝。查询实际引用不支持列、不可解析定义仍拒绝。
- [x] 复用 GroupedYearComparison.projectedRows 的类型化多重集，禁止为比较额外运行 Q0。原文 A 与 C 不同或反序漂移→SOURCE_RESULT_MISMATCH；任一改写不同→RESULT_MISMATCH；两者立即停止。两库未命中行或无关列不同但结果一致→只允许 RESULT_ONLY + datasetEquality=UNVERIFIED + OBSERVATION_ONLY。未跑完不能报 MATCH。
- [x] 用 JDBC 记录逐项证明没有额外表数据校验、无摘要游标、无影子查询；不要误禁业务聚合、零行绑定与 validDates。验证原有类型、列数、返回行数、字节预算和警告保护仍有效。

验证：`./mvnw -o -Dtest=CloneChecksTest,DualIndexComparisonTest test`。提交 T17。

## T18 签发、测量和反序复验

- [x] 新建 cli/DualIndexTrialsTest，复用两侧独立签发。rows 测 DATE 和同列 OR；group2 复用案例 214 的 HAVING 下推，补别名歧义、聚合不合法、NULL、冲突、已有过滤和证明失败。Q0 非法、候选生成异常与“合法但无候选”分开，前两类不能自动改走 A/C。
- [x] 测试 K0 无收益而 K1 有收益、K0 赢家与新增键相关候选不同、多个候选选键、签发漂移和计划变化。仅用 AST 绑定和 K1 普通 EXPLAIN 筛选，不进行 K0 实测预选，不凭估算强选。
- [x] 顺序执行 K0→K1、K1→K0，复用 GroupedYearComparison.run 和类型化结果，不修改 AutomaticTrials。筛选零样本，预热 1 + 正式 8，四格最多 72 次，A/C 36 次，其他请求另计。错结果后零样本。前后计划差异标 PLAN_CHANGED。
- [x] 假时钟测试：首轮预热四格各 2 秒估算 144 秒，提前返回 BUDGET_INSUFFICIENT；检查 120 秒总限、5 秒清理预留、单条 5 秒、预算等号与超时竞态。未知耗时不当零，不为估算追加探针，不缩轮、不超额。中止保留观察但不得判收益。
- [x] 验证标签、类型、精度、NULL、重复行、同结果不同行序、空集、警告、超行/字节、错结果立即终止。用旧 EVENT_ID、他人事件、缺权限、超大无符号 TIMER_WAIT 和单轮缺失验证不补零、不重试。结果变化压过收益，读数缺失只封锁依赖边，反序矛盾不强选。
- [x] 核对首轮至末轮身份、结构、原文结果和签发稳定；在首轮通过而第二轮失败时保留首轮观测但不声明完整收益。

验证：`./mvnw -o -Dtest=DualIndexTrialsTest,DualIndexComparisonTest,IndexMatrixTest,WorkloadCompareTest,AutomaticTrialsTest test`。提交 T18。

## T19 CLI 接线、报告和隐私

- [x] 在 cli/Main.Compare 接入--index-schema、--expect-index 两个成对参数，明确互斥与退出 0/1/2。新建 DualIndexCliTest，覆盖全部参数缺项、缺隔离确认、非法形态、默认关闭、密码 EOF、输出已存在、符号链接和文件竞争。无开关路径字节级兼容。
- [x] 文本和 JSON 共用脱敏模型。核对结果级证据、两轮计划、行数、耗时、每条比较和原因、evidenceCompleteness、uncertainEdges、writeCost=UNKNOWN。部分证据报告能下的结论，不把联合收益说成索引单独收益。私有 SQL 文件原子排他创建，最小权限。
- [x] 实现设计 §5 timing 及预算提示。验证 stderr 与 stdout 分离、未执行阶段 null、结果比较为子项不重复加总，服务端时间与端到端时间分离。完整观测无收益或计量不足退出 0；不可比、执行超时或预算中止退出 1；参数错误退出 2。
- [x] 植入 SQL 字面值、库表键名、用户、URL、密码、堆栈、嵌套异常和数据摘要哨兵，覆盖 stdout/stderr、私有文件及失败分支。公开件不得出现哨兵；密码和行数据在私有件同样禁止。拒绝或未完成必须可机器识别。
- [x] 核对 compare、workload --index-summary、verify 老用法无额外连接或请求。更新 README.md、README.en.md、REFERENCE.md，注明单实例、结果级证据限制、日期证明潜在扫描、最大执行次数、允许形态、K0/K1 准备及安全退出。

验证：`./mvnw -o -Dtest=DualIndexCliTest,DualIndexTrialsTest,WorkloadIndexSummaryTest,WorkloadDeadlineTest test`。提交 T19。

## T20 真库与发布门禁

- [x] mysql/DualIndexIT 只用固定合成数据。启动前验证外盘 mysqlqa、专用 socket、挂载、镜像和回环地址，拒绝主机覆盖。测试管理员在临时容器里准备双 schema，准备结束后只将 reader 交给打包 CLI。记录每个连接的命令范围；验证失败、取消均无残留。
- [x] 8.0.20、8.0.44、8.4.4 各跑 rows 日期、group2 下推、无改写 A/C、多候选、无明确收益/未选键、已有覆盖、权限过大、计数不可读。独立准备百万行宽表，含未投影 JSON/TEXT；复核请求清单和工具耗时。补“输出相同但数据分布不同”、输出不同、反序漂移、临时遮蔽与连接中断。测试注入仅限内部，无外部绕过参数。真库不要求每例提速。
- [x] 按下方覆盖率口径，在相同样本、授权和环境下记录可用性，至少一条大表正例及每形态一个完整正例；未获得实值的模板保留缺口，合成通过不得标为业务覆盖。
- [x] 用新版独立校验脚本或扩展 B/auto-optimize/collect_index_v06.py 的独立入口，不混用旧夹具或分母。由两轮原始读数重算证据与原因；篡改版本、JAR、顺序、键角色、行数、中位数、结果一致标记、部分证据依赖、筛选次数、超时状态和收益均应拒绝。缺测负控必须不报收益，必测正例缺失阻断发布。保留失败记录，禁止跨运行补格。
- [x] 更新 B/operations/evidence.py 新套件身份，原 19 套件 39 项独立核验；旧 v0.6.0 口径独立回归。以归档 v0.6.0 包验证默认路径请求、覆盖和性能。历史基线、SOAR 构建参数及收集器命令见[上版计划](2026-12-15-workload-index-lab.md#命令与环境)。超出 15% 按旧规整组复测，禁止选取最快轮。
- [x] 同一干净构建串行完成以下命令及历史收集器。记录版本、源码、JAR SHA-256、测试数、未测项和回退方法至 B/acceptance/实际日期-readonly-index-compare/。公开件只允许白名单字段。只提交源码、测试、文档和脱敏报告；正式发布另行确认。

    ./mvnw -o package
    python3 -m unittest discover -s benchmarks/business-sql
    python3 -m unittest discover -s benchmarks/business-sql/parity
    ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify

### 覆盖率与工具成本验收

- 分开列真实授权业务、公开、合成三种来源。复用历史 29 条公开指纹和 controls、extended、business-v04、group-page-v05 的适用样本，记录版本、清单摘要、来源、参数是否可用及去重规则。同一来源窗口同一 checksum 只计一次，固定代表样本；多轮、多版本不相加。没有获授权业务样本就写未测。
- 每组分母 N=该窗口全部有效导入模板（不是 Top N）。按同一清单输出入选、实值获准、形态准入、成功完成 A/C（含四格）、完成四格、结果一致且计数完整的模板数及各自占 N 比例。完成指实际跑满规定轮次，不能把缺测写成已验证收益。另给按获准样本为分母的完成率，标明与全量分母不同。
- 累计耗时覆盖率=结果一致且计数完整模板的历史累计秒数之和 / 全部有效导入模板历史累计秒数。保留分子、分母；无时间权重、零分母或未知来源写 UNKNOWN。未授权不执行；无样本不等于语法不支持。按最早阻断原因归类 NOT_SELECTED、NO_SAMPLE、UNAUTHORIZED、UNSUPPORTED_SHAPE、结构/权限、结果不同、预算不足、计量缺失，另列 A/C 缺 B/D 原因。全表校验阻断应为 0。覆盖率不等于节省量。
- 分别展示工具预检、筛选、执行、结果核对及总墙钟，并核对旧路径没有额外 JDBC 请求。跨库时间变化只记录本次观察；若强行宣称全表等价、确定因果或生产收益，阻止发布。

发布否决项：目标越界、额外全表校验、写请求、连接泄漏、错误归因、误报结果一致、隐私泄漏、历史覆盖下降或必测正例缺证据。缺真库环境只可完成单测，不得标记 T20 完成。

## 实施记录 · 2026-12-22

- 设计修订 522d710。独立分支 codex/readonly-index-v061。T15 共享证明和判定、T16 双连接截止时间、T17 结构差异、T18 顺序测量、T19 CLI 与 T20 真库夹具的 Java 基线为 795df9a。T16 的 CLI 联合用例随 T19 提交。按实际依赖集中执行聚焦回归和干净构建，不是每项各跑一次完整回归。
- 失败复盘：专项第一轮 group2 后验计划走了较窄的 verify 语法，已改为复用准入树；第二轮同名临时表准备改为显式列定义；第三轮 8.0.20 异步断连记录尚未消失，测试最多等两秒，只轮询管理元数据，不重跑业务样本。随后三版 DualIndexIT 同构建通过。
- 补充命令（同一构建、同一外盘专用引擎）：`python3 benchmarks/business-sql/auto-optimize/collect_dual_index.py` 核验三版原始报告；`python3 benchmarks/business-sql/auto-optimize/dual_coverage.py` 只在临时 8.0.44 容器重放历史适用子集；工具成本使用 `tool-overhead.py --baseline-version v0.6.0` 加归档包及本次构建。
- [本地同构建验收](../../../benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md)：2060 项 Java 单测、142 项 Python 测试、20 套件 42 项集成测试全通过。旧路径覆盖与成本核对通过。未获得真实业务样本授权；已发布源码，不附带 JAR。
