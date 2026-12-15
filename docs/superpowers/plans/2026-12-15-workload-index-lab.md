# MySQL Plan Advisor v0.6.0 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** 对慢查询集合归并物理索引建议，在一次性合成克隆中分别验证改写、加键和写入代价，不让业务连接获得 DDL 权限。

**Architecture:** [详细设计和判定口径](../specs/2026-12-15-workload-index-lab.md)。T11 是产品读侧的独立增量，T12–T14 是隔离实验与证据。复用现有 AST、字典、签发、计数和报告，不做用业务报告驱动 DDL 的桥接。 只读双库对照属于 v0.6.1，本版不实现、不预留接口、不作为门禁。

**Tech Stack:** 使用现有 Java 21、Maven Wrapper、JUnit 5、Jackson、Testcontainers 与 Python 3 标准库，不加常驻组件。

## 工作约定与路径

- 在独立项目仓库从 v0.5.0（a6c0db78b4de8369a8692373adf4f90f0d61c95f）开始，不提交父目录。core/cli/workload 相对 src/main/java/advisor，测试同名包和 mysql 相对 src/test/java/advisor；bench 为 benchmarks/business-sql/auto-optimize，B 为 benchmarks/business-sql。下列新增类名是拟定名。
- 每节先写最小失败测试，用节尾命令确认失败原因后实现，逐项复跑并记录真实结果。每个交付点 git diff --check、独立提交，再勾选完成项。禁止在同一 target 并行构建。缺外盘、旧包或 oracle 时可继续无库测试，不能宣称验收通过。 T11–T13 仅跑相关单测与阶段实验，T14 才在干净目录跑完整历史门禁。
- 所有数据库命令先核对专用 mysqlqa 挂载、虚拟盘、socket、镜像及资源余量；缺任一项停止，不拉起默认引擎，不访问业务库。仅执行测试夹具。禁止把私有文件、JAR、凭证、构建目录加入 Git。

## T11 跨模板归并（无需 Docker 可先交付）

### T11a 核心保留一次覆盖判断的证据（P0）

- [x] 先用 IndexGroupNamingTest 记录原单模板输出与 JDBC 序列。新增 core/IndexCoverageEvidenceTest.java，覆盖 IndexAdvisor 普通访问和 derivedLookups 两个过滤点。断言被覆盖候选虽不进入旧建议列表，仍留下来源、用途、覆盖原因。测同键过滤与排序不同结论、等值前导列、整体逆向扫描、混合方向、截断前缀及不可信绑定。
- [x] 修改 core/IndexAdvisor.java，在已有 covers 和 coveredOrder 判定处按需保留证据；通过现有分析路径传递给汇总，按来源保留用途。禁止将 ExistingIndexReport.coveredByProposed 反向套用。无证据则标缺口，保持旧 SDK 构造和默认 JSON 兼容。
- [x] 核对核心证据在建议被过滤时仍可达；未开启时不构建汇总，不增加 SQL 解析、字典请求或额外连接。
- [x] 验证：./mvnw -o -Dtest=IndexCoverageEvidenceTest,IndexGroupNamingTest,WorkloadSchemaIndexesTest test。提交 T11a。

T11a 本地验证：IndexCoverageEvidenceTest、IndexGroupNamingTest、WorkloadSchemaIndexesTest、RecursiveIndexPolicyTest、WorkloadOnlineCliTest 共 63 项通过。

### T11b 纯归并、排名与 CLI（P0）

- [x] 新建 cli/WorkloadIndexSummaryTest.java，构造 A/B/C=70/20/10 秒、Top 2。断言同键跨别名共三个来源但只计两模板，键热度 90/70 秒、全局并集 90 秒；一键已覆盖后待验证 70 秒。再测零分母、精确小数、并列稳定排序、同名异库、表名大小写、异序列、重复键名、跨块同别名、部分失败、排除项和未选中项。 加同键部分来源已覆盖、部分待测，断言待测热度只计后者。
- [x] 在 cli/WorkloadIndexSummary.java 实现一个包内纯归并器。输入排名与本批已确认事实，使用不可变定义及来源、按 checksum 去重、按键前缀查找重叠；排序后生成 K1…，不拼接列、不读 SQL、不保存连接。按设计 §2 输出分组、并集覆盖和缺口。

- [x] 扩展 WorkloadSchemaIndexesTest、WorkloadOnlineCliTest 和上述汇总测试。已有 (a,b,c) 对 (a,b) 为已覆盖；反序、候选之间的长短关系不得误删。前缀截断、不可见、函数键、方向未知、权限不足、同名临时表、同表定义漂移不能标为可建。comparisonOnly、fixedReferenceView、additionalFixedReferences 不能计入分子。
- [x] cli/WorkloadOnline.java 只收集核心确认的事实，WorkloadIndexAdvice 保留单条展示，WorkloadCommand 接开关及文本/JSON。归并器不做第二次覆盖判断、不遍历报告 JSON、不从预览提取定义。缺证据不猜测；同表定义漂移撤销该表结论。用唯一哨兵核对各输出和失败路径。
- [x] 参数组合非法退出 2、零连接；不带开关旧版快照不变；带开关与仅 --soar-index-advice 的连接及 JDBC 请求逐条一致，DDL/DML 执行数 0。以实际打包 workload 输入验证组顺序与来源引用，不只测纯函数。
- [x] 验证：./mvnw -o -Dtest=WorkloadIndexSummaryTest,WorkloadSchemaIndexesTest,WorkloadOnlineCliTest,IndexGroupNamingTest test。提交 T11b。若元数据缺口导致所有键均不可确认，先定位原证据链，禁止用“已检查索引名”替代覆盖证明。

T11b 本地验证（2026-12-15）：72 项聚焦测试、2022 项 Java 单测通过。WorkloadReleaseIT 在独立 mysqlqa 的 MySQL 8.0.20、8.0.44 上运行打包 CLI，两个版本均验证 JSON 和文本：F0、F1 共用 K1，待验证热度 90/100 秒，F2 的 K2 已有覆盖；模板所有来源统计与待验证统计分开。JDBC 请求序列使用测试替身逐条对比。首次沙箱内打包有 3 项回环监听权限错误，允许本机监听后全量通过。此处不代表 T12–T14 或 8.4.4 已验收。

## T12 三版本受控读实验（P0）

### T12a 先证明隔离和样本来源

- [x] 阅读 mysql/IndexExperimentIT.java、RecursiveCommonIndexIT.aliasControls、cli/ExperimentReader.java、bench/index_lab.py 和 collect.index_cases。冻结历史 14 个 ID、两个旧版本的报告格式与基线。新建 bench/index-v06.tsv，包含 id、shape、fixture、seed、expectedKeyParts、expectedCells、expectedReason、writeTracks、origin。保留 0/201–213，增加 214；列出共用键模板和多键组合。固定预期不能从本轮输出反向生成。
- [x] 新建 mysql/IndexLabTest.java 与 B/test_index_lab.py，先测拒绝任意 URL、凭证、SQL、DDL、卷、非专用 socket、错误镜像、未确认版本、用户构造键名、残留表和重复 ID。验证异常时的销毁与超时路径。直接 Maven 运行也要覆盖引擎拒绝测试。
- [x] 优先复用 IndexExperimentIT；仅共用逻辑确需拆分时提取测试助手 mysql/IndexLabFixture.java，复用原装载和 installSql 白名单；新建 mysql/WorkloadIndexIT.java 负责三版新矩阵。保留历史 IndexExperimentIT 输出。用项目已有 external_engine 预检，Java 入口复核实际 Docker endpoint 与已验引擎身份，不仅判断环境变量是否存在。无镜像不自动拉取。账户按管理员、只读、固定写入分离，凭证仅存本地。
- [x] 每版用 201–212 真实绑定校验结构化建议；0、214 通过现有自动候选入口取得 Q1，先确认生产路径能给出目标索引。0 必须源自 DATE 改写后范围条件，214 必须来自下推后的过滤。缺失则先为该受限形态补建议与反例，或明确阻断；绝不硬编码为已命中。213 验证已有覆盖、零建键。至少一个共享键在同一次装载中供两个模板使用，建键次数按物理定义断言。 同一组未变数据可共享装载。逐项注入漏键、列序错、多余键、已有覆盖和不安全改写，核对设计 §3.1 的原因码及零错误建键。
- [x] 验证：./mvnw -o -Dtest=IndexLabTest,WorkloadIndexSummaryTest test；python3 -m unittest discover -s benchmarks/business-sql -p test_index_lab.py。提交 T12a。

### T12b 核对每格与读收益

- [x] 新建 cli/IndexMatrixTest.java：原文等价与不等、标签或精度变化、重复行、NULL、空集、错误排序、前缀覆盖、无安全候选、多键组合、同名异表键、possible_keys 假命中、不可归属事件、超大无符号 TIMER_WAIT、少一轮、超时、警告和结果超限。先验证 A/B/C/D 的缺格原因，不允许用零补缺。
- [x] 扩展测试侧 cli/ExperimentReader.java，沿用 GroupedYearComparison.run 与 typed rows、现有计划节点。mysql/WorkloadIndexIT 构造 K0→K1、K1→K0 两次全新对照。核对表结构、数据摘要、实际差异键集合；每个状态一个只读快照，记录 1+8 轮顺序、返回行、计划路径、选键证据、计量和缺口。保留生产签发校验，不开放外部候选。检查 A/B、C/D 及跨状态结果一致。 K1 只因性能过滤时，验证同一候选重新证明后才能标 FIXED_CANDIDATE_CONTROL；任一安全证明失效或目标不同均不得执行。测试中确认无对外绕过入口。
- [x] 用确定性 8 轮读数验证 §3.4：100/10/95/11 → REWRITE_ONLY；100/98/8/9 → INDEX_ONLY；100/95/90/5 → COMBINED_GAIN；100/20/95/21 不能把 D 对 A 归给索引。补两项各自有效、回退、无收益、空集、缺格、缺测、错结果和反序冲突。核对 10% 和 1 ms 边界、检查行增加、未选键。文本与 JSON 复用同一结论，跨克隆不用配对胜次、不评分。
- [x] 运行 ./mvnw -o -Dtest=IndexMatrixTest,IndexLabTest,AutomaticTrialsTest,WorkloadCompareTest test。确认专用引擎后独立打包并执行阶段命令，核对每版本所有 ID 及成本字段，提交 T12b。

T12 阶段验证（2026-12-15）：21 项聚焦 Java 测试、3 项 Python 入口测试、2 项历史 IT 和 3 项新 IT 通过。三版各 15 例、528 次正式读，结果一致，0/214 都重新签发并观察到组合收益。208 空结果不判收益，213 只测 A；212 键组出现回退。当前两种可改写形态不走性能跳过分支，未引入 FIXED_CANDIDATE_CONTROL 旁路，缺签发即阻断。事件归属和无符号计数溢出复用 WorkloadCompareTest。写入、独立重算和完整发布门禁尚未验收。

## T13a 建键与空间成本（P0）

- [x] 扩展 IndexLabTest 与现有夹具：单独计 DDL 墙钟，刷新统计后读取同口径字节与差值。测零差、负差、缺权限、组合键不拆分、已有覆盖零 DDL、共享键成本不重复。记录持久化设置和 tmpfs 限制。
- [x] ./mvnw -o -Dtest=IndexLabTest test，真库与 T12b 或 T13b 合并验证，不因缺少写测阻断独立的读侧报告；写成本标未知。提交 T13a。

T13a 阶段验证（2026-12-15）：2034 项 Java 单元测试、5 项阶段 IT 通过。三版各 11 组，正反序共 1584 次正式读，计数齐全。已核对建键次数、两侧分配值及有符号差值。此次 8.0.20 的 214 原文加键没有选中新增键，一轮达到回退阈值，另一轮未达到，保留 INCONCLUSIVE，不用前次结果替换。三个版本的 0 均观察到组合收益，212 均回退。临时库使用 tmpfs，不推算生产写收益。

## T13b 代表性写入与负控（P1）

- [x] 新增 mysql/IndexWriteCostTest.java。固定时钟与 1000 个有序值验证 P50/P95/P99 取第 500/950/990 个；预热不入分母；测 10% singleWriterTps、20% 且 1 ms P95的等号和略低边界。覆盖负差值、零分母、总墙钟与耗时求和不同、单次超线、两次同向、写失败、超时阻塞、连接丢失、行数错误与摘要不符。 单独 P99 翻倍不能判回退；非索引列也退化时标注归因不确定。
- [x] 测试包 mysql/IndexWriteCost.java：0、214 各测 INSERT 和按主键修改索引列；仅 214 加按相同主键更新非索引列 amount。五条轨迹各两状态两次反序，每侧预热 100 次、正式 1000 次；每版正式 20000 次、预热 2000 次。记录正式区间、成功/失败数、错误率、singleWriterTps、P50/P95/P99。不得把单连接结果解释为最大 TPS。按设计 §4 限时，失败不重试。
- [x] WorkloadIndexIT 断言新增键差异、写前和写后两侧摘要与预期一致。验证 reader 无写权限、writer 无 DDL 权限、实验结束无残留容器和持久卷。注入读快写慢、写成本未知、组合键空间和无新增键，不能给自动部署结论。
- [x] 执行 ./mvnw -o -Dtest=IndexWriteCostTest,IndexMatrixTest,WorkloadDeadlineTest test 和阶段真库命令。按版本记录真实 TPS、P95/P99 及空间，不能删除未达收益案例。提交 T13b。

T13b（2026-12-15）：外盘 mysqlqa 三版各 20000 次正式写、2000 次预热。5 条固定轨迹各自从相同初态正反序运行，按主键逐行校验预期终态；异常停止，不复用旧样本。读者和写者分别核对授权。完整运行未确认连续两轮同指标写回退，但保留 MIXED 和未知成本，不能解释为生产无代价。

## T14 独立验收和文档

- [x] 先写 B/test_index_v06.py，篡改版本、JAR、种子、case ID、顺序、结果摘要、选键归属、缺格原因、计数、主键序列、建键数量、百分位和推荐结论，均应失败。嵌套未知字段、SQL、路径、凭证、异常消息不得进入公开输出。
- [x] 新增 bench/collect_index_v06.py，从同一运行清单重算矩阵、四种边际与联合变化、键使用、写代价及缺口。不得将上一轮的成功样本补入本次。扩展 bench/index_lab.py 在无参数模式输出三版新摘要，旧历史文件仍按原约束验证。B/operations/evidence.py 按实核对新增套件/数量，保留旧 18 套件 36 项身份要求；8.4.4 的旧 indexTrials 与新矩阵分别标明，不能混计。
- [x] 干净目录执行完整门禁。固定旧 JAR、SOAR 哈希及工具开销按 v0.5 约定，工具基线改用 v0.5.0；先检查 tool-overhead.py 对 v0.4 的固定断言，新增独立基线选择与对应测试，不覆盖旧路径。旧路径无新增 JDBC、无覆盖下降，P95、批耗时、峰值内存超 15% 整组复测并排查。新开关单列额外耗时、模板与键数量。
- [x] 三版至少 45 个案例记录，完整读增益和无增益对照、已有覆盖、每版 20000 次正式写（含一条非索引列负控）。每个版本至少一项新增键确实被选中，至少一项索引边际收益在同版两次反序均达标。未达到则只报告实测与原因，不宣称性能改进。任一隔离、正确性、历史门禁、必测计量或脱敏失败阻止发布。
- [x] 更新 README.md、docs/optimization-backlog.md、bench/README.md 和 B/acceptance/实际日期-index-v06/，列源码提交、JAR 哈希、失败与未测范围、回退方法。只提交源码、测试、文档和脱敏报告。正式发布另行确认。

T14 本地验收（2026-12-15）：[报告与证据](../../../benchmarks/business-sql/acceptance/2026-12-15-index-v06/README.md)。Java 2038，Python 55+84，集成 19 套件 39 项。审核后增加无候选模板定义漂移检测、同表不同别名真实选键核对和主机覆盖拒绝。历史样本出现计时缺失，按同一构建整组重跑三版历史矩阵，未替换单个案例或轮次。三版新读写实验独立同一 runId，21 项篡改负控拒绝，旧路径无额外 JDBC，性能未触发复测线。发布需另行确认。

### 命令与环境

复用 v0.5 的 MPA_V03_JAR、MPA_V04_JAR、MPA_SOAR_ORACLE 与专用引擎验证方式。MPA_V05_JAR 为归档的 v0.5.0 验收包，SHA-256 为 399fbc09d1db640027de19f1c9e2a566cecf0fa3038b2f349cccefa7d1855609。使用同一次干净构建，三版新证据必须有共同 runId。

阶段真库（项目根目录，先完成预检；新目录先打包，测试代码或源码有变则重新构建）：

    ./mvnw -o -DskipTests package
    ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify -Dit.test=IndexExperimentIT,WorkloadIndexIT

完整验收（新目录，同一次构建串行执行）：

    ./mvnw -o package
    python3 -m unittest discover -s benchmarks/business-sql
    python3 -m unittest discover -s benchmarks/business-sql/parity
    ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
    python3 benchmarks/business-sql/operations/evidence.py
    python3 benchmarks/business-sql/auto-optimize/collect_business.py --runs target/business-v04 --output target/business-v04-summary.json
    python3 benchmarks/business-sql/auto-optimize/collect_group_page.py --runs target/group-page-v05 --output target/group-page-v05-summary.json
    python3 benchmarks/business-sql/auto-optimize/collect_index_v06.py --runs target/index-v06 --output target/index-v06-summary.json
    python3 benchmarks/business-sql/test_index_v06.py
    python3 benchmarks/business-sql/auto-optimize/tool-overhead.py --baseline-version v0.5.0 --baseline "$MPA_V05_JAR" --candidate target/mysql-plan-advisor-0.1-SNAPSHOT.jar --output target/tool-overhead-v06.json
