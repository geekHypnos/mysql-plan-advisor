# MySQL 自动优化引擎：候选生成、真库对照与择优实施计划

> 2026-12-12 · T0–T11 在下述受限形态内实施并通过本地验收。按任务逐项执行，先写失败测试，再做最小改动，保留验收证据。下文路径相对 mysql-plan-advisor。配套[缺口清单](./optimization-backlog.md)与[现状基线](../benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/README.md)。

**目标**：用户输入单条 SQL 或 pt-query-digest 报告，程序直接输出慢因与证据、可选优化 SQL、验证前后的计划、实际检查行数、耗时和推荐理由。没有安全候选、没有明显收益、无法实测也必须给结论。以有效优化的业务耗时覆盖率衡量进展，不以规则数或生成 SQL 数量衡量。

**架构**：沿用 Java 21、现有解析器、QueryScope、ColumnResolver、MysqlAdvisor、JDBC、JUnit 和 Testcontainers。共用语义绑定、候选选择及对照逻辑；不再造 SQL 解析器、插件框架、任务平台或优化器搜索树。生产实现只用 Java，不依赖 SOAR 二进制或人工解释。

## 1. 分阶段交付

|阶段|范围|独立交付与退出条件|
|---|---|---|
|M1 首版|A01–04、A10；单表有界列投影，先接 DATE 和同列 OR，保留已有分组 YEAR|至少一个真实可运行的三候选案例；正例、无收益、结果不同、不能测四类均有独立报告；两版同构建通过|
|M2 扩展|A05–08；分组、JOIN、子查询、分页|每次只放开一种形态，各自具备准入、生成、反例、实测和退出开关，不因一类通过放开其他类|
|M3 索引试验|A09、A10；仅一次性隔离环境|独立工具验证索引收益和代价，不能改变现有只读入口的权限模型|
|后续|B01–08、C01–05|缺口清单单独排期；慢日志采集、平台和发布不是本轮前置依赖|

**优先级**：先做 T0–T2，确认能在不执行 SQL 的情况下生成并解释候选，然后做 T3–T6。首版不自动处理任意 SELECT。新增行为均显式开启，关闭即可恢复原路径。

## 2. 用户看到的行为（已实现，扩展形态需额外指定 --auto-shape）

- 单条：`compare --auto-optimize --sql-file query.sql --isolated-readonly ...`。沿用现有连接参数和私有输出约定；不接受手填的候选 SQL。
- 批量：`workload --digest digest.json --mode compare --auto-optimize --top 5 --target-profile isolated.json --isolated-readonly --password-stdin --format json`。Top N 仍按导入模板 Query_time.sum 降序，不能按实测耗时重新排列。
- 只看方案：`workload --digest digest.json --auto-optimize --format json` 默认离线。静态条件不足只给诊断和待核对条件，不猜列类型。显式 analyze 可读元数据和普通 EXPLAIN，不能执行原文或候选。
- 自动模式与手选 `--soar-rewrite`、`--accept-soar-semantics` 互斥；参数冲突按既有 CLI 用法错误退出，零 JDBC。原 compare、verify、workload 参数和输出不变。
- 新增可选对象 `optimization`，含 `baseline`、`candidates[]`、`decision`。基线只存一次，各候选记录稳定 ID、规则链、blockId、原始 UTF-16 span、前提、状态、原因码、普通计划、结果比较、逐轮实测和差量。复用已存在的报告结构；若引用共享字段，JSON Pointer 必须能解析。文本与 JSON 由同一结果生成。
- 批量公开报告只给定位和原因，不含原 SQL、字面量或候选正文。完整 SQL 复用 `--include-sql --private-report` 的受限新文件；单条命令仍按现有用户明确请求的输出边界。日志、异常、归档不得含凭据、DSN、原始结果行。

示例（说明决策形态，非实测数据）：

    原文：SELECT id FROM orders WHERE DATE(created_at)='2024-02-29' AND (state=1 OR state=2)
    A：仅把日期条件改为半开区间
    B：仅把同列 OR 改为 IN
    C：同时应用两条规则
    C 的完整 SQL：SELECT id FROM orders WHERE (created_at >= '2024-02-29' AND created_at < '2024-03-01') AND state IN (1,2)
    缺实测权限时：decision=INCONCLUSIVE，reason=COUNTERS_PERMISSION_DENIED；
    展示已取得的计划和一致性结果，不输出赢家、虚构倍数或零耗时。

## 3. M1 详细任务

### T0 · 冻结基线和口径（A10）

文件：新增 `benchmarks/business-sql/auto-optimize/`，复用现有 public-cases、workload 夹具和 PtDigestReader，未授权的业务样本留在本地。

- [x] 固定输入 SHA、版本、来源、时间窗、报告覆盖范围、模板 ID、调用数、累计秒数、参数来源、代表 SQL 身份、表定义、索引、数据量与会话条件。区分真实绑定样本、指纹、合成复现、未知。没有可授权样本不得用指纹代替。
- [x] 建立至少 12 个可复现控制：DATE、OR、组合、原分组 YEAR、无可用索引、已有优质计划、空集、重复与 NULL、类型不明、未绑定参数、无计数权限、超限。另用至少一份真实公开聚合报告走完整导入；公开样本缺对应数据时只验排名和拒绝理由。
- [x] 固定同一批次去重后的导入模板为分母，分别按模板数及累计秒数统计每个阶段。每条模板每阶段最多计一次；Top N 未运行、无样本及失败都留在分母。未导入部分只报告未知，不宣称全库覆盖。缺数值或分母为零返回 unavailable，不补零。
- [x] 阶段分别是有诊断、已生成、已准入、结果一致、完整实测、已推荐；对照相同批次的旧版，另列各阶段失败原因和高耗时未覆盖 Top。推荐模板累计耗时占比不是实际节省比例，不用单个代表样本外推全周收益。合成夹具独立统计。
- [x] 测试：100、60、40 秒三个模板，Top 2 中只有第二条获推荐，哪怕有三个候选也只算 1/3 和 30%；无调用次数、过滤报告、并列和匿名指纹各有反例。

### T1 · 共享候选与拒绝契约（A01）

修改 `src/main/java/advisor/core/{MysqlAdvisor,RewriteCandidate}.java` 的使用处。优先复用已有记录，不修改公开构造器；必要时新增内部 `OptimizationCandidates.java`。CLI 只负责装配，不生成 SQL。

- [x] 先写 `OptimizationCandidatesTest`：重复候选、同文、候选超限、候选顺序稳定、危险预览不可执行。保留所有规则来源及未选原因。
- [x] 以原 SQL 的同一次 AST 匹配和列绑定生成 Finding 与候选。候选保留来源、前提和原文位置；二次解析只用于检查生成物，不能把新版本偏移量用来切原文。
- [x] 候选上限 3 个，不含原文；按固定规则顺序产生 A、B、A+B，不递归排列组合。只合并完全相同的 SQL 与相同语义前提；不以指纹相同为由合并不同实参。ID 用条目内稳定序号，不用 SQL 字面量。
- [x] 区分未命中、缺元数据、列归属不明、预览、超预算、语义风险和不支持的验证形态。每个未推进阶段同时给机器码、人话原因及下一步，优先沿用已有原因码。

### T2 · 首批自动生成规则（A02）

复用 `core/QueryScope.java`、`ColumnResolver.java`、`SqlRewriter.java`、`SelectRewriteSequence.java` 和 `cli/WorkloadRewrites.java`，先查已有单规则实现，避免复制匹配器。

- [x] 先补 `DateRangeRewriteTest` 与 `OptimizationCandidatesTest`。DATE 仅接受已绑定 DATETIME 与合法日期，下一天可表达，并且有可核查的完整日期数据前提；不能用 sql_mode 替代数据证明。TIMESTAMP、零日期风险、未知字典、越界均不得自动执行。
- [x] OR 仅接受同表同列、比较域一致的等值常量；首批限定整数列和可表示整数。混合类型、NULL、跨别名、函数副作用、未知排序规则不进入组合。沿用原 or2in 的更严格限制。
- [x] 组合仅允许相同查询块、不同且互不重叠的顶层 AND 分支；从右向左应用原文区间，保留括号及投影。拒绝跨块、嵌套混合 OR、共享可变 AST、重复改写；单条失败不丢失另一条独立候选。
- [x] 用上节样例断言三个完整候选、证据和再运行结果。组合候选二次执行不再改变；单规则候选可以继续命中另一条规则。验收闰日、年末、微秒、重复值和带注释输入。

### T3 · 安全准入和一致性（A02、A03）

修改 `core/CheckedRowQuery.java`、`cli/WorkloadTarget.java`、`ExplicitRewriteComparison.java`、`GroupedYearComparison.java`。只提取实际共用的测量函数，不重写现有 YEAR 路径。

- [x] 先写代理连接测试。原文无授权、来源不符、多语句、未绑定参数、写入、锁、文件、变量、未知函数等在打开连接之前拒绝。依赖字典的判断只能在授权后读元数据；候选生成后再独立校验，失败时不执行该候选。不能把“未执行查询”写成“零 JDBC”。
- [x] 限专属隔离只读连接、可信目标和同一 InnoDB 一致性快照，核对表身份、临时表遮蔽、列类型、来源参数和会话条件。只执行程序在当前请求生成并重新准入的 SQL；不复用借用连接做实测，不扩大 verify 权限。
- [x] 保留有界投影限制，每侧每轮最多 10,000 行、8 列、单元 256 字节、合计 2 MiB，取更严格的已有上限。比较列名、JDBC 类型、含 NULL 和重复次数的完整类型化多重集；遇到截断、警告或不确定排序不判等。不得通过给 SQL 加 LIMIT 达到“可比较”。
- [x] 1 轮预热也核对结果，每轮与同轮原文比较。结果不同立即淘汰该候选；基线失败、连接异常、超时、快照丢失则终止整组。沿用请求级 deadline 和独立 abort，cancel 卡住也要能返回；不自动重连补轮次。
- [x] 测试包含借用连接状态、只读回滚、DDL 变化、表同名、结果缺一条重复行、标签或类型变化、空集、越界、无计数权限和阻塞取消。默认不执行 EXPLAIN ANALYZE，不在此路径建索引。

### T4 · 公平测量与决策（A03）

新增纯函数 `core/OptimizationDecision.java` 和同名 Test，复用 `PlanComparator`、现有计划证据与语句级计数器。比较器不依赖 JDBC，单测注入固定轮次。

- [x] 原文和各候选分别采集普通 EXPLAIN，保留路径、访问方式、索引、估算与节点配对降级原因。计划不同不代表不等价，也不证明更快。
- [x] 每组 1 轮预热、8 轮正式，每轮原文和每个存活候选各一次；首轮按原文、A、B、C 排列，前四轮逐轮循环左移一位，后四轮分别反转前四轮的对应顺序，使四条语句各占每个位置两次。不足四条时仍按同一四槽顺序跳过空位。冻结初始顺序，淘汰后跳过空位。最多 36 次样本 SELECT（不含计划和指标读取），共享总时限，不能按候选倍增。旧版单候选测量顺序不变。
- [x] 仅从可归属本次语句的 performance_schema 事件取得 ROWS_EXAMINED 和 TIMER_WAIT。记录每轮次序、单位及来源，禁止用估算、返回行数或迭代器求和补值。计数缺失保留已验证事实，但不得参与排名。
- [x] 首版拟定保守门槛：严格通过结果校验且 8 对指标完整、基线耗时正数；相对基线耗时中位数下降至少 10% 且绝对下降至少 1 ms，至少 6/8 对更快，检查行数中位数不增加。门槛在测试前固定并随报告输出，不是统计显著性证明。
- [x] 合格者按耗时中位数升序，第一与第二差距小于第二名的 5% 时并列展示，不强选。无提升返回 NO_GAIN；结果不同 RESULT_MISMATCH；证据不足 INCONCLUSIVE；不可执行 NO_ELIGIBLE_CANDIDATE。任一原本可比候选因预算或计数缺失而未完成时，不声称全组最优；只列已完成结果。逐个保留拒绝原因。
- [x] 单测 10%/1 ms/6 对/5% 边界及两侧、快但扫行变多、全零、少一轮、快但少行、全拒绝、部分超时和输入顺序打乱。真库测试不硬断言毫秒加速。

### T5 · 接通 CLI 与报告（A04）

修改 `cli/Main.java`、`WorkloadCommand.java`、`WorkloadOnline.java` 及现有文本渲染器；新增 `AutoOptimizeCliTest`。复用同一决策对象，不把 CLI 输出再解析为业务数据。

- [x] 离线、analyze、compare 逐个接入，新增开关与原参数互斥校验。单条与批量共享同一决策、单位、失败阶段及原因；当前手选规则和私有输出策略保持兼容。
- [x] 文本第一屏显示建议、实测范围、基线与候选差量；JSON 给出可定位链路。原来就慢的证据与“可能的慢因”分开。无优化也保留诊断和索引建议。
- [x] 验证时用相同固定观测测试 JSON 与文本一致、可解析引用、退出码、部分失败不丢条目、Top N 分母和排序不变。扫描公开输出、异常和临时文件；私有报告拒绝覆盖，拒绝后不向 stdout 回退输出 SQL。

### T6 · 发布验收（A10）

- [x] 新增 `src/test/java/advisor/mysql/AutoOptimizeIT.java`；双版本用同一合成夹具和命名候选。断言三个候选确实生成、同一快照、每轮结果、计划路径与独立语句计数一致；另跑缺权限、耗时持平、错误改写、超时、表遮蔽。错误候选只由测试内部构造，不开放命令行注入。
- [x] 无库运行 `./mvnw -Dtest=OptimizationCandidatesTest,OptimizationDecisionTest,AutoOptimizeCliTest,DateRangeRewriteTest,BorrowedConnectionTest,VerifyLifecycleTest test`，再运行 `./mvnw package`。Python 两处分别运行 `python3 -m unittest discover -q`：benchmarks/business-sql 和其 parity 子目录。
- [x] 确认外盘挂载、专用 mysqlqa 虚拟盘及 Docker socket 属于同一外盘实例，否则暂停真库步骤，禁止回退默认 Colima。按现有要求提供固定 SOAR 二进制，运行 `./mvnw -Pit test-compile failsafe:integration-test failsafe:verify`；核对两版本和零跳过，不能用单测替代。重跑 82 类语句、188 项对照及旧版 compare/workload 合约。
- [x] 同一源码及构建记录 JAR SHA-256、样本哈希、命令、环境、每轮数据、失败案例、覆盖率和差异。发布条件：无错误推荐、无越权执行、无隐私泄漏、无历史能力退化、至少一例可复现实测推荐和一例明确拒绝。若真实样本不足，只发布夹具结论，不宣称业务收益。源码提交及公开推送另行确认，不上传 JAR。

## 4. 扩展任务与验收边界

- [x] **T7 聚合**：从已有 YEAR 分组扩展至 DATE 分组和可证明非空的 COUNT；先做不改变行数的过滤，再做 HAVING。验证空表、全 NULL、重复、别名、外连接补 NULL 和聚合类型差异。
- [x] **T8 JOIN**：从两张真实表的内连接开始，验证列绑定、连接基数和重复次数；USING/NATURAL、外连接 ON 与 WHERE 边界必须有反例。未证明时仅诊断，不将外连接自动改成内连接。
- [x] **T9 子查询**：从已有 sub2join 夹具转为受控在线能力。先证明 IN 与半连接的重复与 NULL 语义，再评估相关子查询；NOT IN 含可空列、非确定性 LIMIT 拒绝。
- [x] **T10 深分页**：只在可证明唯一全序、同一快照且能保持投影及顺序的情况下比较延迟关联。新增有序逐行比较；并列键、缺唯一键、结果截断均拒绝。需要客户端传入上页游标的方案仅作迁移建议。
- [x] **T11 索引实验**：独立测试管理员在一次性克隆上安装候选，读账号只跑对照。对照原文/改写 × 原索引/新增索引四组；每组从同一数据快照开始，DDL 不夹在只读快照中。核对实际安装、计划选用、结果、检查行数、耗时、建索引时间和空间；未测写入负担标未知。清理仅限本次生成的实例，禁止对业务库、外部传入库或现有卷做 DDL。补测 12 条别名连接和现有键覆盖反例。

T7–T11 各自重复 T0、T3、T5、T6 的相关验收，先出本阶段设计与失败用例再扩执行白名单。B/C 类事项不作为主线验收已完成项。

## 5. 执行结果

[同构建验收与逐轮证据](../benchmarks/business-sql/acceptance/2026-12-12-auto-optimization/README.md) · [命令与样本](../benchmarks/business-sql/auto-optimize/README.md) · [剩余缺口](./optimization-backlog.md)。

- M1 新增 --auto-optimize，默认 rows；旧 compare 原样保留。缺失比例用 JSON null。未引入新的优化器或服务。
- M2 额外指定 --auto-shape group、join、semi 或 page。T7 的 DATE 是分组查询中的日期过滤，不是按任意表达式分组；T8 只放开显式别名的双表 INNER JOIN；T9 只实测简单正向 IN，相关引用不能证明安全则拒绝；T10 只接受单整数唯一全序。
- M3 独立 Java 夹具和零参数启动器，不接受外部数据库或任意 DDL。12 条别名连接实建键列与同构建物理建议逐条一致。写入成本未知。
- 同构建 1,944 Java、119 Python 测试及 34 项集成测试通过。真实七天样本只有指纹，不能推算周节省额。验收阶段未推送、未上传 JAR，后续 B/C 项不计入完成范围。
