# v0.6.3 实施计划：先核对 SOAR 有效能力，再补自动改写和真库验证

2026-12-23 · 按第三轮审核修订，T27–T30 已执行，T31 三版自动实测通过，整体验收见[记录](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-v063/README.md)。以[详细设计](../specs/2026-12-23-soar-automatic-v063.md)为准。基线 [v0.6.2](https://github.com/geekHypnos/mysql-plan-advisor/tree/v0.6.2)，目标是补有效行为缺口，不是增加规则、入口或测试数量。以下命令和文件是实施约定，未执行的新能力不能算已通过。

**顺序**：T27 核对证据、冻结差异 → T27b 补齐有效能力 → 按需执行 T28 单表 OR、T29 正向 IN → T30 双入口与拒绝测试 → T31 三版本复算。每步先写失败测试、最小改动、跑相关回归并独立提交。T27 未过不做新入口。B = benchmarks/business-sql，A = B/auto-optimize，Java 包前缀 advisor。JDK 21+，沿用 Maven Wrapper、JSqlParser、JUnit、Jackson、Testcontainers；不新增生产依赖。

## T27 核对 183 项有效行为，冻结自动改写基线

- [x] 复用 B/parity/soar_v062.py 的 historicalLedger 与 current-entrypoints.csv、历史 release-rows.json 逐项对齐。按 category + key 验证 188 项唯一，列明 2 个未启用编号和 3 个空操作。有效集合 123 诊断、20 改写、21 索引、19 分派合计 183；82 类语句另表，注明 77 类有定位、5 类仅有限策略。
- [x] 先读既有证据，按[设计 §1](../specs/2026-12-23-soar-automatic-v063.md#1-要解决的缺口)生成四类状态及每项证据来源。只对有变化、差异或证据不足的项补最小正反例，不能把历史账本复制成“本版已测”。至少记录模式、实际入口、预期/实测、差异首例、下一步。只导出标识和脱敏摘要；复用原收集器，不建长期维护的第二份清单。
- **范围调整**：在现有摘要中为每项、每种适用模式标记 `CURRENT_MYSQL`、`CURRENT_CLI`、`CURRENT_UNIT`、`HISTORICAL` 或 `NONE`。记录可复查的测试名或报告相对路径、构建摘要、版本及结论。T27 用 v0.6.2 旧包新跑的结果仍是基线，不是 v0.6.3 的当前证据。T31 只对同一候选源码或 JAR 的实际复测标当前。
- [x] 扩展 B/test_automatic_v063.py：拒绝历史证据冒充本版、仅单测冒充 CLI、模拟 JDBC 冒充真库、缺证据却标已验证、同一项多来源重复计数。验证四状态互斥、总数 183，保留各模式的局限和冲突。
- [x] 排序：错误结果、误诊、错误表归属和能力回退优先；其次是固定上游有效但缺失的行为，其后才是项目扩展。确有更高优先级缺口时，先复审 T28/T29 的取舍，不追加平行项目。兼容预览与自动执行是两列；上游不安全做法只能在隔离参照中验证，不能为了对齐作为推荐执行。

- [x] 核对 [v0.6.2 逐例结果](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/automatic-v062-summary.json) 的 SHA 与 MPA_V062_JAR。发布只提供源码，旧包须来自本地验收归档；若仍在 target，先验哈希并移存到不会被 clean 覆盖的本地归档位置，再配置环境变量，禁止入库；SHA 不符停止，不拿当前源码重新打包冒充。核实固定 SOAR 归档和重建件，沿用 B/parity/soar_v062.py 的提交、输入、开关、输出分类、23 项生命周期及原有摘要校验。离线只跑一次，不按 MySQL 版本重复跑。
- [x] 以 A/automatic-v062.tsv 为唯一原文目录。其 go720 等记录中的 joinKeys 是历史分组提示，不是单表执行入口，按新旧包分别路由。新增 A/automatic-v063.tsv 只记增量 id、预期入口/原因、结构 id、预期标签/类型/行袋与必要的合成变体；不复制原文。沿用 B/replay_rewrites.py 的固定源码提取逻辑读取 13 个 go 输入，不从文件名猜行号；尤其 725/730 不在现有同名 13 例 JSON 中。其余按两个 direct 文本逐行读取。区分紧凑 JSON 数组指纹和原 SQL UTF-8 授权散列；分号、空白和大小写原样核对。
- [x] 新增 B/test_automatic_v063.py，验证 13+20+25 唯一、原版 8/11/39、三来源不重计、混入合成行或少一例报错。go738/742/746 归一组，go734 独立；semi9/25 一组，semi12 独立；semi1/2/4/17 不以别名数量刷分。输出旧版已测、原未测但可测、旧版拒绝、缺证据及首个原因，缺计量不可填零。
- [x] **先定安全集合，再看运行结果。** 对每条固定原文预标可安全改写、应拒绝或待证明及依据；条件包括数据类型、SQL 模式、表定义和已知语义，不能按程序支持与否选样。冻结 S、负控和结构分组及其摘要。待证明单列，不得默认为负控；变更要留原清单、理由和前后两套统计。验收脚本需拒绝事后缩小分母、把入口计为等价、把未知计为新增、两入口相加及重排遗漏。
- **范围调整**：旧包基线：go OR 跑默认 rows，项目 JOIN 试 joinKeys 及原清单已有入口；semi 跑 semi、semiKeys，星号和否定保留明确拒绝；having 跑 groupFilter。按同形态最多 10 条分批，单独命令各自预算，不增加业务命令 Top 上限。用现有 AutomaticShapesIT 的打包 CLI 调用与隔离 MySQL 8.0.44 先预演；旧版 rows 可含 SQL 的输出仅留本地私有目录。无权、超时、故障不能标记为旧版不支持。T31 再按三版各自新旧结果计差集。 对 go720、semi1、semi2、semi4、semi17 逐条记录旧入口命中、获准候选与计量；任一旧入口可测即记已有，不借旧版不认识新形态来制造差距。无共同比较条件的记未知。
- [x] 保留 A/automatic-v062.sql；A/automatic-v063.sql 新增 city(country_id INT, col INT, col1 TINYINT, col2 INT)。主夹具固定七行 (1,1,1,9)、(2,NULL,9,2)、(3,2,3,1) 两次、(4,NULL,NULL,NULL)、(5,8,9,9)、(NULL,7,1,NULL)，再直接加入下表六行（col 均为 NULL）。不把区分错误的行留作可选变体。

|country_id|col1|col2|专门检查|
|---:|---:|---:|---|
|10|3|99|漏掉 col1=3|
|11|99|2|仅第二列命中|
|12|1|2|两组均命中仍只返回一次|
|13|NULL|2|左侧 UNKNOWN|
|14|3|NULL|右侧 UNKNOWN|
|15|NULL|NULL|两侧 UNKNOWN 不返回|

- [x] 无排序按行袋核对，独立预期 go720 → [1,2,3,3]，go734 → [1,2,3,3,11,12,13,NULL]，go738/742/746 → [1,2,3,3,10,11,12,13,14,NULL]。用错误候选删 col1=3、改 OR 为 AND 或互换两列常量，验证夹具能区分。
- [x] 历史 t1/t2 保留不动；对两包另跑必测分布：外键 [1,1,2,3,NULL]、内键 [1,1,2,NULL]，七条正向目标均期望 [1,1,2]。再追加内键 3：无过滤目标变为 [1,1,2,3]，OR/IN 过滤目标仍为 [1,1,2]；空内表和全 NULL 内表均为空。逐条核对列标签（含 semi4 的 x）、类型、重复数和 NULL，不用候选输出反推期望。

**T27 退出条件**：交付 183 项四状态与证据来源、58 条输入的路由与结构映射、冻结的 S 和负控、带原编号的差异清单。明确哪些未测、哪些缺实现，不以旧包跑不通作为开发依据。旧包或参照不可核验则暂停受影响项。通过后先做 T27b。

## T27b 按真实缺口补齐有效能力

- [x] 按设计 §1 最低证据矩阵逐模式复核，冻结必修、仅补证据和复审延期三组。在原账本视图中按 `category + key` 列出受影响模式、最小复现、上游预期、本地实际和优先级。先处理错误结果、误诊、错表、越权或回退，再处理上游有效而本地缺失的功能，最后才是自动实测扩展。没有证据时先补最小对照，不凭猜测重写。
- [x] 对本版每个确定缺口选择下表的一种处理，记录对应源码、测试名和验收结果。只改原有模块，不按 183 个编号新建类、平台或重复清单。

|发现|最小处理|复核依据|
|---|---|---|
|已有实现但证据不足|先补针对性测试，能通过则不改业务代码|实际使用的入口、正例及拒绝/不命中例|
|本地结果错误或旧版回退|先提交可复现失败的测试，再修对应判断或绑定|原失败样本转绿，相邻负控及旧路径不退化|
|核心行为缺失或部分覆盖|按用户可见能力补最小实现；涉及本次 OR/IN 的交 T28/T29|相同配置下对照输出、位置、适用条件和限制|
|上游行为不安全或固定版无行为|不强行签发；分别验证兼容预览、安全替代或保持原样|明确原因且无越权执行，不将拒绝算作等价实现|

- [x] 针对涉及的模块运行相关测试：诊断核对编号、级别与定位；索引核对物理表、列序和已有索引；分派核对开关、模式与请求清单；改写核对语义及候选资格。按需使用 `./mvnw -o -Dtest=<相关测试类> test`（替换占位符）、已有 parity 回放或定向 CLI 测试，不对每个条目重复启动数据库。
- [x] 对每个实际差异记录修复后证据、前后状态和剩余限制。T28、T29 分别选择“仅补测 / 原地补缺 / 受限扩展 / 复审延期”。高优先级缺口超出预算时先复审替换任务；保留原分母及被替换目标，不以静默延期凑通过率。

**T27b 退出条件**：独立修复项已过相关回归；交给 T28/T29 的项已有复现、准入边界和测试目标；延期项有原因、影响及下一步。无差异可跳过编码，不跳过证据记录。无关的关键错误未解决，不启动低优先级扩展。交接项由对应任务实现，T31 统一核销。

## T28 多列 OR：复用同一次规则匹配

- [x] 按 T27b 决策，在 core/OrToInTest、OptimizationCandidatesTest 先测五个原文。默认 rows 的既有同列行为不变；多列不能因本次更新在旧命令、双库或回放里静默执行。先确认 OrToIn.candidate 已生成哪些候选，缺的是类型证明、签发还是解析。
- [x] **条件分支**：只有 T27 证明既有受限入口不能满足需求，且会影响默认执行或隐私边界时，才新增一个显式 orKeys 和包内 OrKeys、OrKeysTest，挂到 AutomaticShape.Kind.orKeys、expanded、构造预检、refs、definitionIssue、alternatives、parseGenerated。显式分支，不让现有 groupFilter 的兜底 else 接管新形态。若不新增，跳过该枚举和分派改动。对需要补齐的路径复用 CheckedRowQuery 的持久定义与宽度保护；校验完整 WHERE 为纯等值 OR、直接投影、项数与列数限制。不得修改 OptimizationCandidates.sameInteger 让所有入口放行。
- **范围调整**：**准入与诊断分开测**：检查 Q0 原始节点及左右方向，不能只看 OrToIn.term 归一化结果。已证明同列的 `a=1 OR A=2` 允许合组；`1=a OR a=2`、`a=1 OR a IN (2)`、`a=1 OR a IN (2,NULL)`、文本常量、直接 NULL、非法项夹在合法项之间均拒绝 A 的自动路径。逐例核对原诊断/预览不被删、无部分改写、无签发；结构拒绝在 JDBC 前完成。区分实现范围限制、语义风险及缺少证明。
- [x] 从 inspectAutomatic 现有 SqlRules.Matches 取唯一匹配，复用 span 和已绑定的 Term；以 TableUniqueness.fits 逐列校验整数字面量，使用同一匹配的 OrToIn.candidate 或现有报告候选，不能两次生成。按首次出现列序复核 Q1 的每组列、原字面值与次数、单项保留、组间 OR、投影及尾部。若单表预检需要借用已有解析结果，避免再次解析 Q0。无证明只返回原因。
- [x] T28、T29 共用整数边界测试：取原 token 解析 BigInteger 后检查列域和 Q1 重新解析值。覆盖 9223372036854775806、9223372036854775807、9223372036854775808、18446744073709551615、18446744073709551616，分别用 BIGINT 与 BIGINT UNSIGNED。越界必须拒绝，域内但现有 long 路径不能无损往返时明确拒绝并记录缺口；不得截断、回绕或用浮点代替。
- **范围调整**：边界：2/16/17 项、1/2/3 列、重复值、可空列、不同宽度、无重复列、未知域、TINYINT 127/128、UNSIGNED 255/256、负数、文本/数字混用、IS NULL、不等式、额外 AND、子查询、别名和多表。注入跨组挪值、漏列、OR 改 AND、增 LIMIT、改投影，均不能签发。go725/730 不执行候选。
- [x] 验证：`./mvnw -o -Dtest=OrToInTest,OptimizationCandidatesTest,JoinKeysTest,AutomaticShapeTest test`。若新增 OrKeysTest，加入同一测试列表。通过后提交本步，不修改旧版冻结文件。

## T29 正向 IN：按缺口扩展 semiKeys，复用 MembershipJoin

- [x] 在 SemiKeysTest.fixedInputs 保留原 #6/#22，按 T27b 决策补 #9/#12/#25。#1/#2/#4/#17 优先用已能满足要求的旧入口做回归；仅未覆盖的无过滤形态需要扩展。分别断言各入口接受/拒绝及原因，不能硬编码七条都必须由 semiKeys 处理。go508 保留星号原文作为拒绝对照。
- [x] 若需补无过滤，SemiKeys.scope 将外层 WHERE 必需与内层可缺分开；构造、prove、build、verify 四处同步处理空过滤。所有新增过滤形态也须同步修改这四处。保留既有 AND 分支；仅增加同内键两等值 OR、同内键正向整数 IN。MembershipJoin.filter/groupedKeys 已有输出逻辑，优先直接复用，不拓宽兼容回调。不得对 NULL 调 conjuncts、对 IN 强转 BinaryExpression、把 OR 拆成 AND 或新做 OR→IN。
- [x] 分别检查内、外列真实存在及所属别名；源列与内键同域同符号，过滤每个常量在域内。Q1 按内键去重且唯一连接，外层不加 DISTINCT；无过滤 Q1 不得凭空增加过滤。用既有 SelectGuard 复解析，逐节点复核，严禁通过拼接未审查的原文片段回避校验。
- **范围调整**：正反例：IN 长度 1/2/16/17、OR 值序颠倒、重复值、NULL、NOT IN、非同键、外层残余 AND、隐式相关、别名遮蔽、投影别名冲突、错误操作符、星号、聚合、LIMIT。双测外层重复与内层重复，不只检查行数。分别注入漏内层 GROUP BY、过滤移外层、OR 变 AND、删 IN 中一个值、改投影标签、内层列误绑外表及改错 ON 键。每项断言不发候选 EXPLAIN 和业务执行；对语法合法的错误 SQL，仅测试夹具另行核对差异，不能依赖结果碰巧相同放行。
- [x] 验证：`./mvnw -o -Dtest=SemiKeysTest,AutomaticShapeTest,GroupFilterTest,JoinKeysTest test`，另跑现有 MembershipJoin 相关测试。要求v0.6.2 已支持路径在三个 MySQL 版本均无退化。

## T30 双入口、报告和安全

- [x] 先修测试兼容点：原 AutomaticShapesIT 会断言 semi9 被拒绝。保留 0.6.2 历史 TSV/摘要与旧包预期，新包仅在实现并验收该分支后按增量清单覆盖该行；避免旧矩阵与新矩阵双计。同一批不得以首条记录的旧入口替代不同样本的基线。新增 city 与必要的 t1/t2 变体须在旧矩阵结束、变更数据分布前后明确隔离，确保两包读同一状态。 定向运行前先适配入口遍历和规则断言，未知入口必须报错。

- [x] 检查 cli/Main、WorkloadCommand、WorkloadTarget、AutomaticComparison、AutomaticReport、core/MysqlAdvisor 的枚举分派及帮助。新开路径复用 expanded 的保护，orKeys 仅在 T27b 确认需要时接入，旧路径保持原约定，SOAR 名分别为 or2in、sub2join。本地规则码与诊断同源，不能将不认识的规则默认解释成半连接。旧 rows 默认语义、输出和 JDBC 请求数不变。
- **范围调整**：在代理 JDBC 测试中分别断言：授权或原始语法预检失败零连接；绑定/域证明失败可读必要元数据但无业务执行；Q1 篡改或复核失败零候选 EXPLAIN、零业务执行。不得由宽松入口兜底。B 的合法内层 IN 与 A 生成的 IN 应通过各自检查。两入口的公开报告区分未准入、未签发、未实测与无收益。
- [x] 扩展 AutomaticShapesCliTest：同一实值经 compare、授权 workload 生成一致候选与位置；固定读数下决策一致。混合模板保持累计耗时排名，拒绝项不阻塞下一项。无授权、未绑定、伪造映射、跨库、锁语句、超长 SQL、Top 11、replay/dual 组合先拒绝；校验文本/JSON/错误输出不带哨兵，私有文件拒绝覆盖和符号链接。
- [x] 复用 AutomaticShapesIT.issuance 和代理 JDBC：未签发、篡改、另一连接、重复消费、临时表遮蔽、证明失效、断连均拒绝。核对无候选零业务执行、完整成功 18 次，超时不迟到提交，计数截断或过期无赢家。完整预算和判定沿用[设计 §3](../specs/2026-12-23-soar-automatic-v063.md#3-入口安全及报告)，不加二次全表比对。
- [x] 验证：`./mvnw -o -Dtest=AutomaticShapesCliTest,AutoOptimizeCliTest,AutomaticTrialsTest,WorkloadDeadlineTest,WorkloadCompareTest,DualIndexCliTest test`。CLI 错参退出 2、执行失败非零、完成但无收益不是错误；业务命令不得新增对 SOAR 二进制的依赖。

**T30 退出条件**：在隔离 MySQL 8.0.44 定向复核本次变化及负控；通过后再启动三版本完整回归。

## T31 同构建真库验收及交付

- [x] 仅复用同构建、同版本、同环境、同入口及夹具、同轮次满足完整性要求的记录，不跨轮拼装；离线证据不重复生成。按 T27b 原编号逐项回查：本版选定的有效能力缺口必须有修复和复测证据，或有复审确认的范围调整。核对历史与本版、四状态与五种来源，不从 58 条样本外推 183 项。未解决的错误结果、越权、旧入口回退或伪造证据阻断交付。

- [x] 复用 AutomaticShapesIT 三版参数化套件、外盘预检、只读授权和管理员审计，不加容器编排或重复启动数据库。额外正例做小表人工行袋、空集、NULL、重复行和有界规模对照：city 加十万行不匹配值，t2 加十万重复键；另有索引/无索引实验仅用夹具管理员。约束每个结果不超过预算，变体按同结构计一次。首轮失败原样保存；必要时同构建整组三版重跑，禁止挑轮次或替换单例。
- [x] 在 A/collect_automatic_v062.py 上增量扩展，保留历史读取和既有断言；新版本输出独立路径。将固定 69 行、30 个已试、旧 SHA、go 前缀推断有序、旧包有 order 即全部视为成功等假设改为按版本清单检查。仅有完整轮次、结果一致且归属可靠才算旧/新可测；rows 若有多个候选，核对目标规则与实际签发，不借其他候选记功。
- **范围调整**：复算 8 对原始计数、中位数、胜次、推荐、明显回退、误推荐，校验 runId、版本/镜像、JAR/源码/夹具摘要、原文与候选身份、两入口一致性。增加脚本反例：漏行、跨轮、重复结构、错列、错误 winner、调换来源、伪造扫描和客户端时间冒充。证据不完整不报收益；真实业务样本、固定输入和合成数据分别统计。 每版按[设计 §4](../specs/2026-12-23-soar-automatic-v063.md#4-统计完成标准与止损)分别报告入口覆盖、上游原例、安全签发、签发后完整验证；双入口按交集统计。旧新双方可判定才算差集，单边未知、补测、误拒、安全拒绝、回退单列。
- [x] 对 5 条上游 OR、7 条正向 IN 逐例核验；与旧 8 条合并的证据目标为至少 20/58，不是新增 12 项 SOAR 能力。按 T27 冻结的结构和真实缺口验收；若旧版已经可测，必须保留回归，不能靠新增枚举、变体或多跑一版充数。保留旧 7 锚点及 13 条专项正例。无误签、误推荐或旧路径回退；每项未覆盖行为须附原因与处理计划。
- [x] 工具开销脚本追加 v0.6.2 归档身份与 [冻结报告](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/tool-overhead-v062.json)；旧模板请求、覆盖与决策不退化。P95、批耗时、峰值 RSS 任一增加超过 15% 时整组复测并解释，仍超限阻断。更新中英文 README、REFERENCE、差距表、日期化验收报告及本计划；不推送或发布，另行确认。 禁止新增全局优化器、自动分派框架、成本模型、规则注册平台、数值解析系统或整套版本化验收脚本副本。

### 最终回归顺序（复现命令）

先验证外盘挂载、mysqlqa 两块虚拟磁盘真实路径和专用 socket，沿用 v0.6.2 的旧包、SOAR、tmpfs 环境。只用本地固定镜像 8.0.20、8.0.44、8.4.4；任一条件不满足就停止，不回落默认 Docker。在独立 Git 检出中运行，不使用缺少 .git 的源码归档；WorkloadIndexIT 必须读取可核对的 revision。先配置本地归档变量 MPA_V03_JAR、MPA_V04_JAR、MPA_V062_JAR 及固定 SOAR 路径 MPA_SOAR_ARCHIVE、MPA_SOAR_ORACLE 和 MPA_SOAR_BUILD=archive-c12ae96-go1266。只在 mysqlqa 外盘预检通过且 MYSQL_ADVISOR_IT_TMPFS=true、专属 socket 已配置时运行。全量仅在联调通过后串行运行一次，新 target 不混用历史证据。

```sh
set -eu
B=benchmarks/business-sql
A="$B/auto-optimize"
J=target/mysql-plan-advisor-0.1-SNAPSHOT.jar
git rev-parse --verify HEAD
PYTHONPATH="$A" python3 -c 'from index_lab import verify_engine; print(verify_engine())'
test "$(shasum -a 256 "$MPA_V03_JAR" | cut -d' ' -f1)" = 6a2f527898559b6c24dc5478637774902dd1db3916bbdaeea5486666cb73e1a3
test "$(shasum -a 256 "$MPA_V04_JAR" | cut -d' ' -f1)" = 375d20f87da51321386e8025955750949607034885fa69f759c5777167782190
test "$(shasum -a 256 "$MPA_V062_JAR" | cut -d' ' -f1)" = 151b36b8ccfa187fcc3aeb353192275688211038c834b3b9637977beb890a2fe
./mvnw -o package
python3 -m unittest discover -s "$B"
python3 -m unittest discover -s "$B/parity"
python3 "$B/parity/effective_v063.py" "$J" > target/effective-v063.json
python3 "$B/parity/effective_v063.py" "$J" target/effective-v063.json > target/direct-v063.json
python3 "$A/collect_automatic_v062.py" --soar-only --output target/soar-v063.json
./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
python3 "$B/operations/evidence.py" > target/operations-v063-summary.json
python3 "$A/collect_business.py" --runs target/business-v04 --output target/business-v04-summary.json
python3 "$A/collect_group_page.py" --runs target/group-page-v05 --output target/group-page-v05-summary.json
python3 "$A/collect_index_v06.py" --runs target/index-v06 --output target/index-v06-summary.json
python3 "$A/collect_dual_index.py" > target/dual-index-v061-summary.json
python3 "$A/dual_coverage.py" > target/coverage-v061.json
python3 "$A/collect_automatic_v062.py" --v063 --effective target/direct-v063.json --soar target/soar-v063.json --runs target/automatic-v063 --output target/automatic-v063-summary.json
python3 "$A/tool-overhead.py" --baseline-version v0.6.2 --baseline "$MPA_V062_JAR" --candidate "$J" --output target/tool-overhead-v063.json
```

保持既有 21 套 45 项集成身份与所有负控，新增场景不冒充新增套件。结束后仅停止本轮启动且无其他任务的 mysqlqa。交付只包含源码、测试、文档和白名单摘要，不含 JAR、原始执行记录、凭据或个人路径。

### T27/T27b 执行记录（基线，不是本版通过声明）

- 旧包 SHA 与 T31 一致；三版在相同小表上，go720 经默认 rows、semi17 经 semi 已有相应规则、结果一致及八对计量。其余四条 OR 默认入口为 COMPARISON_DOMAIN_UNPROVEN；其余六条正向子查询在 semi、semiKeys 未获准。按原 TSV 顺序关联校验和，不按增量 TSV 排序推断。
- 冻结安全集合：原 8 条 MEASURED 加增量 TSV 的 12 条，原 11 条拒绝中去掉 semi9，另加 go508/513/518、go725/730 为本版准入负控，其余未证明。拒绝不表示 SQL 必然不安全。合成数据不计入分母。
- 必修：or2in 多列签发（显式 orKeys，不能放宽默认 rows），sub2join 无过滤及同键 OR/IN（原 semiKeys）。仅补证据：go720、semi17、原锚点及静态诊断对照。其余只有历史证据的元数据、分派、索引和改写分支保留原编号，不凭入口改动；有可复现关键差异必须重新排期并阻断交付。

### T28–T30 执行记录

- OR 复用诊断报告的候选与绑定位置；显式 orKeys 不改变默认 rows。semiKeys 保留 AND，允许无过滤、同键 OR 和整数 IN。供 compare 与授权 workload 选择。
- 8.0.44 定向验收：12 条双入口、同一候选、标签、类型和含重复及 NULL 的行袋；补做内表新增键、空表、全 NULL。预检单次签发、跨连接、遮蔽及篡改拒绝。首轮发现执行器去末尾分号，第二轮发现不同 Q0 生成相同 Q1；按真实执行文本和 Q0 唯一会话审计后通过。定向输出不拼入 T31。
- 单独复现命令：已打包、专用环境与旧包确认后，运行 `./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify -Dit.test=AutomaticShapesIT -Dv063.focus=true`。定向与整轮使用不同的干净构建目录。

### T31 范围和执行说明

最终验收：三版自动专项、21 套 45 项集成检查、2,080 项 Java 单元测试、155 项 Python 测试及独立复算通过。整套复测的原因和限制见[验收报告](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-v063/README.md)。发布版本：v0.6.3。

勾选表示完成本次共同验收范围；标为「范围调整」的任务以本文实际覆盖说明为准，不代表 183 项全面等价。为避免重复建设，清单、Java 夹具、既有测试与收集器共同承担验收；没有将所有描述性反例逐一新增为独立方法。归档清单覆盖 58 条的身份与分类；基线不遍历任意入口组合，优先核实目标规则和原可接受路径。旧矩阵对已测及拒绝项复核原对应形态，增量 OR 检查默认 rows，增量 IN 检查 semi 和 semiKeys。表内不属于本轮证明范围的仍列为未试，不作为未实现或净新增。新增 10 条相对所测旧路径，按结构扣除别名变体与既有能力后为 4 类。

自动实测和元数据预览分开记账。类型安全无法证明、程序适用范围限制和无收益不会自动互相转化。公开版本只含白名单摘要；初轮失败记录保留本地，复测按受影响的整套及其完整版本矩阵执行，不择取单次数据。复算通过前不得将 Maven 成功视为最终验收。
