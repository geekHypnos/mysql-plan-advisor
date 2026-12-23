# v0.6.2 实施计划：SOAR 三条重点改写的对齐与真库验证

2026-12-22 · 按第二轮审核修订，**三条 P0 已接通，全量回归与复算通过，已发布**。[详细设计](../specs/2026-12-22-automatic-shapes-v062.md) · [上版基线](https://github.com/geekHypnos/mysql-plan-advisor/tree/v0.6.1)

第一目标是固定 SOAR 的 or2in、sub2join、having：把已能诊断、预览或依赖字典的 SQL 推进到安全的自动签发、同快照比较和可解释判断。第二目标是复用同一链路支持业务变体。没有直接覆盖增量时，不能用 DATE、EXISTS、分组范围或新增枚举数量代替。上游不安全文本只对照，不执行为建议。

## 2026-12-23 进度

[三版全量回归与逐例证据](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/README.md)。T21 参照锁定；T22–T24 三条 P0 已实装；T25 两入口与 T26 新套件通过。每版 7 个原文锚点、12 个新增结构。未勾选的复合任务可能已部分完成，不代表整项已验收。

- T23 已加入同模板四种分布及计划提示；T25 已补候选单次签发、失效、跨连接、两入口证据、时间与旧计数边界。复合测试清单中未逐项验证的变体保留未勾选，不能把套件通过当成每种输入都有独立测试。
- T26：2074 Java 单测、60+88 Python 测试、21 套 45 项真库回归通过。首次历史索引采集负控不足，同一构建全组三版复测通过，详情见报告。P1 延期，发布标签为 v0.6.2。
- 复现额外设置：MPA_SOAR_ARCHIVE 指向固定源码归档，MPA_SOAR_ORACLE 指向已核验重建件，MPA_SOAR_BUILD=archive-c12ae96-go1266。使用全新 target，勿合并不同轮次证据。

## 依赖、目录与提交

T21 冻结基线 → T22 JOIN → T23 正向 IN → T24 GROUP → T25 两入口接线及保护 → T26 三版验收。三个策略共用既有机制，不先写抽象层；发现重复且有第二个调用者才提取。T22–T24 新枚举必须先由 CLI 拒绝，直到 T25 同时打通证明、私有输出、脱敏和预算。每步先写失败用例、记录失败原因，再实现、聚焦回归、git diff --check、独立提交。若中间提交可被 SDK 调用，生成物也必须受完整证明，不能保留临时绕过口。

- 基线 b00ca1b，独立 Git 检出，分支 codex/automatic-shapes-v062。禁止从父目录提交；本计划未授权推送、打标签或发布。
- 下文 core、cli = src/main/java/advisor 相应包；同名测试及 mysql 在 src/test/java/advisor。B = benchmarks/business-sql；A = B/auto-optimize。JDK 21+、Maven Wrapper、现有 JSqlParser/Jackson/JUnit/Testcontainers。类名为落点建议，不按文件数验收。
- 复用 v0.6.1 已验收包作为离线和真库基线，SHA-256 必须为 `da908a8c3de2ca7e4914f1d70da70a39137a27376585f02b2852563ebee6cbc8`，运行时用 MPA_V061_JAR 指向本地归档，禁止纳入 Git。比较旧版最接近的既有形态，不能用“旧版不认识新枚举”冒充新增能力。
- 复杂度上限：只增加 joinKeys、semiKeys、groupFilter 三个显式策略；每个复用既有 AST 匹配、证明、测量与报告。不再按组合加枚举，不做第二套优化器、区间求解、候选组合、成本模型或新的生产依赖。T22–T24 只要求 P0。P1 的测试和实现仅在三个 P0 已通过 T25 且可以直接复用时启动；否则延期并记录缺口，不留半成品开关。

## T21 固定 SOAR 参照、历史缺口与同输入基线

修订时已用固定源码归档和 read_cases 核对 90 个行号及输入摘要，三规则 13 条与两个对照文件共 58 条不同原文；此为静态清点，不是候选、语义或真库通过。原始样本、衍生变体分列。每个重点规则的 ≥3 个新增结构允许使用预先冻结的业务变体，但不得将变体记为固定原例通过；例如 or2in 的 #1/#12 去括号归一后若同构，只算一个新增模板。

- [x] 按设计 §1.1 将 current-entrypoints.csv 与历史 release-rows.json 按 category + key 做一次集合校验，拒绝漏项、重复项和分类漂移（125/23/21/19）；82 类审核另算。用已有收集器按规则输出能力矩阵和差异，仅更新本次有证据的列。保留其余规则的原证据、缺口及不适用原因，不要求重做 188 项。
- [x] **T21 出口条件：固定参照可复现。** 核对 c12ae96… 源码归档 SHA-256、源码文件锁、Go 版本、构建参数和二进制全摘要。历史 oracle_rewrites.py 要求 a07b4750…，archive-c12ae96-go1266 实际为 2efbeb65…；同时检查 check_subquery_previews.py 的执行和读报告校验。两个构建分别标识，保留历史校验；不得以新摘要覆盖旧值或只比前缀。
- [x] 对同一原文、开关、字典、模式重放共同样本，优先用原构建；仅有重建件时，先与有身份的历史原始产物逐项核对，再为该构建增加显式校验。对比输出、退出码、未改写与错误分类；每个差异给出复现条件、解释及处置。摘要不明、模式不可比、缺可信历史产物或差异未解释时暂停相关对齐验收，不放宽校验。后续只沿用本阶段已锁定的参照。
- [x] 冻结设计 §1.3 的 58 条：从 ast/rewrite_test.go 按规则与行号取 7+3+3；原 90 条报告以 B/replay_rewrites.py 的 digest(case.sql)（SQL 数组按紧凑 JSON 编码后取 UTF-8 摘要）核对，不混用实值授权 SHA。src/test/resources/fixtures/soar-rewrite-13.json 含 594/602 而不含 725/730，不能拿文件名代替目标清单。另读 parity/direct/or-join-cases.txt 20 条及 subquery-contexts.txt 25 条。行号从 1 开始；上下文 #6/#22 对应合并 28 例的 #9/#25。
- [ ] A/automatic-v062.tsv 仅引用上述既有样本的来源、行号及摘要，不复制 SQL；新合成场景补 SQL 与关联案例号。每项记录规则、模式、旧入口、预期结果与预期拒绝原因；原文、固定参考、Java 兼容输出、Java 安全候选分列。冻结后禁止只挑成功样本。七个锚点先试旧版、验证可准入性并锁定，必要时在 T21 提出阻断，不在验收时换例。

- [ ] 阅读 AutomaticShape、GroupPush、ColumnResolver、AutomaticComparison、AutomaticTrials、OptimizationDecision、WorkloadOnline 和现有测试。列出所有 Kind switch、business/restricted、生成物复核、公开报告、replay 和 dual 准入点。先运行下列基线测试。
- [x] 配套新增 A/automatic-v062.sql 与 B/test_automatic_v062.py。固定 SQL 只用测试库合成数据，沿用 Drivers、t/u、t1/t2 历史表定义与记录；另设大表场景，列至少覆盖 orders(id,tenant_id,state,created_at,amount,active)、tags(tenant_id,k,region_id,active)、regions(id,tenant_id)。复用旧夹具的构造方式，但不改旧表布局。固定 id、来源、模板标识、实值 SQL、形态、最接近旧形态、前提、预期阶段/原因、结果预言、候选数量、规模与分布。文件散列、固定 seed 与每版行数在跑前核对。
- [ ] 冻结三个重点规则各至少 3 个可新增的不同结构和 6 条反例，可复用既有固定例。每类至少一条规模场景。新增结构排除旧版已能完整实测的模板；另保留旧版已签发但缺测的证据。不同参数、括号、表别名、冷热和重复分布不增加模板数。固定锚点不足时用预先冻结的同规则业务变体补结构，不得替换锚点。原 12 个新增模板为争取目标，不强行凑 30 条独立样本。
- [x] 旧包按同一原文尝试所有适用的旧自动入口：join/join3、semi/exists、group/group2 及适用的默认入口。另跑固定兼容预览和元数据模式，不能将历史已有能力记为新规则。保留 business-v04 的 extra、multiple 在旧 exists 下仍拒绝。旧新包按相同 DDL、数据、版本、权限、预算对照，拒绝不填 0 ms。
- [x] 小数据手写预期类型、标签与含重复和 NULL 的行袋或有序序列；大数据用固定生成公式独立求预期数量、关键分布和结果，不以 Q1 输出作为 Q0 预言。先证明测试能发现错误候选，再做实现。产品命令不接受测试预言或用户指定的 Q1。

验证：`./mvnw -o -Dtest=AutomaticShapeTest,BusinessShapeTest,GroupPushTest,AutomaticTrialsTest,WorkloadCompareTest test`；`python3 -m unittest discover -s benchmarks/business-sql -p test_automatic_v062.py`。验收点：冻结清单、重复 id/缺参/漏原因检测、旧包 SHA 不符拒绝。

## T22 joinKeys：SOAR or2in 的 JOIN WHERE 自动验证

- [x] 原封不动跑 7 个上游 or2in 输入与 20 个 JOIN 固定输入的兼容模式；保留单表、不等式、NULL、跨列和多区域的旧差异。记录预览与实测边界。自动入口首先验证 #1、#12（裸 JOIN ... ON、括号 OR），再测复合键、三表、额外 AND 过滤和右表的同名列。
- [x] 复用 OrToIn.match/regions 和 SqlRules.Matches 的列归属与原位置；只选 WHERE 内单一同列整数 OR，拒绝 ON、混合列、混合域、NULL 常量、跨块、两个目标或 DATE 同时可改。验证 IN 的值、标签、括号、其余 AND、重复数和 NULL 列值。#2 跨别名、#3/4 ON 根与括号、#8 自连接、#10 USING、#17 UNION 均不得从预览升级到业务执行。重复常量不当成多个独立取值刷覆盖。
- [ ] 在 JoinKeysTest 与作用域测试覆盖两表、三表、复合键、右表同名列、额外 AND、反向 ON 和跨租户重复。拒绝前向引用、断边和混合域。单列四类缺口：多列 OR 局部合并、非相邻同列、已有 IN 与 OR 合并、ON 内局部合并。对照 734/738/742/746、JOIN #3/#4/#13/#19，区分已有预览与自动拒绝；不重写 OrToIn。
- [ ] **可选 P1**：仅沿用现有 DATE 范围生成。验证日期属于后加入表、同名列、闰日与分数秒；仅针对绑定表检查一次 validDates。目标跨度外的 ON/WHERE 不变。拒绝 TIMESTAMP、非法日期、次日溢出和多目标。

验证：`./mvnw -o -Dtest=JoinKeysTest,QueryScopeTest,ColumnResolverTest,AutomaticShapeTest,BusinessShapeTest test`。通过条件：DDL 与 AST 证明齐全才产生唯一完整 SQL；原连接重复数和日期外谓词不变。

## T23 semiKeys：优先补 SOAR sub2join 的正向 IN

- [ ] 在 core/SemiKeysTest 固定 508/513/518 和 25 条上下文的期望。原有 28 条按固定回调文本、语义风险、Java 安全模式及实际执行分栏。上下文 #6、#22 原样进入自动验证（内层 > 和 =）；旧 t2 缺匹配时保留空集负控，另建有匹配、含重复的非空分布，不替换历史。确认未限定内列缺失时不会意外绑定外层。
- [x] 复用 MembershipJoin 的普通安全路径，不用 reference；只为受限正向 IN 签发。验证 NULL 外键、空内集、内键 NULL、同键部分合格、内侧重复、重复投影、标签和外层别名冲突。对照固定文本引入歧义、无效列、行数放大的情形，禁止执行为产品候选。
- [x] 分开准备外小内大、外大内小、高重复、内侧已有索引四种场景，保留同一模板身份。观察原生半连接、派生物化、临时表以及整句检查行和耗时。物化未实际出现不编造标记；另用计划样例和固定慢读数验证“更慢不推荐”。不强制某版本必须选某计划。
- [x] 使用固定 JSON 计划对照原生半连接、仅候选物化、双方均物化、可比访问路径不变、无法配对五种情况；真库按观察记录。文本和 JSON 说明证据与未知原因。缺字段不得臆测，不能用节点配对代替整句读数。

- [ ] **可选 P1**：在 SemiKeysTest 复用去重回连检查测单键带过滤、双键反向与过滤交错；注入漏租户、交叉连错键和外部引用。EXISTS 不计入 sub2join 增量。

- [ ] 必测正向 IN 的负例：NOT IN、NOT EXISTS、内层列缺失意外相关、别名遮蔽、嵌套/聚合/LIMIT、星号、保留别名冲突。注入丢过滤、去 GROUP BY、外层 DISTINCT 等错误候选，确认重解析或独立结果预言识别。

验证：`./mvnw -o -Dtest=SemiKeysTest,BusinessShapeTest,ColumnResolverTest,AutomaticTrialsTest test`。通过条件：正例逐行袋一致，错误实现均被生成物复核或独立结果预言识别，旧 exists/semi 契约不变。

## T24 groupFilter：优先补 SOAR having 的原始分组场景

- [x] core/GroupFilterTest 先测 218、222、226。复用 HavingRewrite、GroupedHaving 的已有文本域证明与 splice，不复制实现。保留 COUNT(*) 无别名、原 WHERE 与 ORDER BY，#226 必须整体括起旧 OR。验证大小写、尾部空格、NULL、重复值及行序。只放行完整键升序；未知排序规则、非精确文本域、隐式转换、部分排序、LIMIT、标签歧义均拒绝。
- [x] 拆开 AutomaticShape.ordered() 的两个职责。分页的整数/唯一键约束仍由 page/page2 自己证明；groupFilter 在 definitionIssue 中单独完成文本域和完整分组排序证明，不能进入基表整数唯一键分支。ordered 只传递比较模式。检查 SelectGuard、parseGenerated、AutomaticReport 在 Q0/Q1 和两入口一致。
- [ ] 复用无唯一键且 state 可空、重复的 Drivers；三条原文须按顺序通过，另测含 NULL 组、相同行袋但顺序颠倒、COUNT 标签改变、OR 括号丢失。无排序仍用行袋。旧分页缺唯一键继续拒绝，旧 group2 不放宽。
- [ ] **可选 P1**：整数范围只做同键单界/双界、域校验和直接冲突；测试开闭边界、越界、COUNT 保留、空组、全 NULL、别名冲突及错误移动。需要部分冗余推导或多键归并直接跳过。

- [ ] **仅 P1 启用时**，范围分支拒绝：范围跨两键、同侧多界、非分组列、浮点、别名与物理列冲突、ORDER/LIMIT、OR、聚合别名、ROLLUP、SUM 谓词、COUNT 门槛未投影。反例注入 >= 变 >、误移聚合、遗漏 WHERE、调换投影；核对列标签、类型及 NULL。

验证：`./mvnw -o -Dtest=GroupFilterTest,GroupPushTest,GroupedHavingTest,AutomaticShapeTest test`。通过条件：移动仅改变过滤位置，不减少任何保留组的输入行；优化器自动下推时允许无收益。

## T25 接通两入口、输出和安全门禁

- [x] core/MysqlAdvisor、cli/Main.Compare、WorkloadCommand、WorkloadTarget、AutomaticComparison、AutomaticReport、WorkloadOnline 逐点核对。新值加入受限、私有、业务形态分支；显式拒绝新值与 replay/dual 的组合。无需引入新的运行器。核对解析、签发、测量、文本与 JSON 整条链路。
- [x] 逐一检查业务策略硬编码：AutomaticShape.parse/parseGenerated、SelectGuard 受限模式、MysqlAdvisor.inspectAutomatic 中单键 EXISTS 文案、issuedBusinessSql、AutomaticComparison.restricted、WorkloadCommand 的私有输出及双库/回放白名单。三类各做“调用错误候选、跨请求重用、证明失效”测试。新规则保留本地码，只有真实对应时附 SOAR 注册名。
- [x] 受限报告 AutomaticReport.accesses 现只留 path/access，补有类型检查的 queryBlock、indexRole、estimatedRowsPerScan 和可证明的物化证据。缺字段或无法配对返回未知，不通过序号猜测；断言 possible_keys 未选、同名表、计划块重排、恶意嵌套属性、文本/JSON 一致。
- [ ] 新建 cli/AutomaticShapesCliTest：同一条 SQL 在同等前提下经单条 compare 和已授权 workload 得到相同规则、候选、拒绝理由；用固定读数断言同决策，真库不要求不同运行的耗时/结论逐字相同。混合模板保持累计耗时原排序，非法项不阻断合法项。缺授权、指纹代实值、目标串改、连接参数注入、跨库、占位符、锁、超长输入及输出路径不安全逐项拒绝。
- [ ] 代理 JDBC 校验请求清单：快照、持久定义、元数据锁、日期证明、普通计划、获准样本、同会话计数、回滚关闭。无授权/非法 SQL 零业务请求；先验形态失败不打开连接。无候选零实测；完整单模板 18 次，默认 Top 10，整批 ≤180 次，不含辅助请求；新形态 --top 11 退出 2。分别测试整批 120 秒、服务端 5000 ms 与 JDBC 5 秒/剩余时限（不能照搬当前 6 秒、不能设 0），8/9 列、256/257 字节、10000/10001 行及 2 MiB 边界、解除阻塞后无迟到提交、cancel 卡死仍可 abort。原单库及双库请求序列不增加。
- [ ] 给 AutomaticTrialsTest 和判定测试补：Q0 漂移、Q1 错一行/一重复/一标签、告警、计数事件错属、某一轮缺失、空集、实际检查行增多、5/8 与 6/8、绝对 1 ms、相对 10% 等号、只快但检查行增加及明显回退。区分检查行持平可过、增加不可过；缺测不补零。失败不得保留 winner。
- [ ] 长 SQL：原文完整但候选截断、两条同前缀、同文本旧 EVENT_ID、事件丢失、异会话记录。至少一个真库场景令 SQL_TEXT 实际截断并核实；缺失原因如实区分权限和事件不可归属。测试不得用模糊匹配、补读旧事件或客户端耗时替代。
- [ ] 对公开文本、JSON、stderr、失败路径植入表名、列名、常量、连接、账号、私有 SQL、异常哨兵；仅新建私有报告可取 Q0/Q1，拒绝覆盖和符号链接，密码与数据行从不输出。公开报告要有计划路径、数字、规则位置、原因和下一步。逐个验证参数错误、执行失败、正常无收益和部分失败退出码，沿用旧命令约定。
- [ ] 同一授权和固定读数下，单条与批量、文本与 JSON 逐项核对规则、拒绝原因、计数、决策及私有候选；只消费已有判定结果，不在渲染器重算。实际不同运行不要求耗时相同。兼容预览文本、原始异常及结果行不得出现在公开计划证据中。
验证：`./mvnw -o -Dtest=AutomaticShapesCliTest,BusinessShapeCliTest,GroupPageCliTest,WorkloadCompareTest,AutomaticTrialsTest,WorkloadDeadlineTest,DualIndexComparisonTest,DualIndexCliTest test`。安全、结果或隐私失败阻断 T26。

## T26 三版本真库验收、计量复核及交付

- [x] 新建 mysql/AutomaticShapesIT，按 8.0.20、8.0.44、8.4.4 各一个参数化测试。复用 IndexLabFixture.engine 与 MysqlTestFixture 校验外盘 mysqlqa 两盘、Docker socket/挂载、回环地址、本地固定镜像与临时数据目录。任一条件缺失停止，不改默认 Docker、不拉取替代镜像。仅测试管理员建夹具、授权、注错及审计；CLI 只拿只读账号，测试结束查无残留会话。
- [x] 复用 T21 锁定的参照和现有 parity 脚本，同一发布构建执行一次 90 条离线改写、23 个注册项生命周期和 58 条重点行为核对，跨清单相同输入且模式相同复用结果。保留既有诊断、语句、索引和分派回归；历史材料标原构建。输出能力矩阵变化和逐例差距，不另建收集系统。
- [x] 三个 MySQL 版本分别验证 7 个原文锚点，两入口都需结果正确、计量完整。每版每规则至少 3 个新增可测结构，至少 1 个非空、≥10 万行基表且有偏斜或重复的场景。每类至少一条真库拒绝，另测临时遮蔽、权限过大、截断、撤销计数和连接中断。正负控独立；不给旧版缺失计量填零，不挑最快轮。
- [x] 保存本地 target/automatic-v062 共用 runId、每版版本号、镜像、同一 JAR/源码/清单散列、场景与请求数、私有 SQL、类型化核对状态和逐轮计数。仅本地短期保存私有文件，不保存密码或结果行。A/collect_automatic_v062.py 独立校验 8 对读数、中位数、胜次、阈值和 winner，不能只信 Java 汇总。篡改版本、id、JAR、顺序、行数、缺测、错结果与固定样本身份、上游参照模式或伪推荐必须使收集失败。禁止跨运行补格。
- [x] 更新 B/operations/evidence.py 只新增套件身份，原 20 套件 42 项独立保留；若无其他新增套件，预期合计 21 套件 45 项。旧 controls/extended/business-v04/group-page-v05、索引矩阵、双库矩阵、公开 29 指纹、固定 SOAR 对照按原口径核验。沿用 v0.6.1 工具开销脚本，新增归档版本散列校验，不替换旧基线。旧模板无额外 JDBC 请求、无覆盖或结论回退，P95、批耗时、峰值 RSS 任一上升超 15% 则整组复测并解释。
- [x] 按下方命令串行验收，最终记录到 B/acceptance/实际日期-automatic-shapes-v062/；更新 README 中英文、REFERENCE、缺口清单及实施状态。报告只含白名单字段，记录未测项和失败原因。禁推 JAR、原始 SQL、连接和原始日志；正式发布另行确认。

### 统一口径

1. 分开报告三组：SOAR 原始重点输入 **13**（7/3/3）、历史扩展输入 **45**（20/25/0）、新增业务结构 **N**（T21 冻结，剔除与前两组同构者）。前两组按原文件与行号，一个原例一条；第三组按结构。固定输入不能换写法，历史扩展或合成变体不能填补上游原例。空分母写“不适用”。兼容行为、可签发、结果一致、计量完整分别列分子/分母，不把 90 条、28 条和 20 条再加进来。
2. 每组按 MySQL 版本列旧版可测、本版可测、新增、回退、仍缺、安全拒绝、未测和首个原因。可测 = 获准候选且跑满、结果一致、计量完整；空结果注明，不得推荐。新增和回退分别为新旧集合双向差集。未测不能归为旧版不支持；拒绝单列，不算成功。判断新增结构时再跨组去重，同一结构按冻结代表实值计一次，不因两入口、多个版本或参数重复计数。
3. **发布下限**：每版新增 ≥9 个 SOAR 路径结构，每规则 ≥3；7 个锚点独立核验，已覆盖的锚点只算回归。P1 不替代该下限；12 个新增结构为非阻断目标。每规则至少一份前后计划与实际行数、耗时对照。未达下限保留缺口并复审，不临时扩大语法。
4. 复用同一逐例结果生成下表，逐版本、逐来源统计。候选是已安全签发的 Q1，不含预览；完整计量还需结果一致。推荐与明显回退率以非空、一致、完整计量的模板为分母；0 推荐可接受并逐项解释。明显回退为耗时中位数同时增加 ≥1 ms、≥10%，检查行增加另列。

|SOAR 规则|命中|生成候选|测满|结果一致|完整计量|推荐|明显回退|误推荐|
|---|---:|---:|---:|---:|---:|---:|---:|---:|
|or2in|—|—|—|—|—|—|—|—|
|sub2join|—|—|—|—|—|—|—|—|
|having|—|—|—|—|—|—|—|—|

5. 独立复算实际读数，空集、计量不全、错结果、超预算、检查行增加、时间或胜次未达标仍给出赢家均为误推荐。**正常样本与负控均须为零**。不同业务来源不混算：合成、公开 QAN、获授权业务分别按来源窗口及 checksum 去重，无 checksum 时用冻结模板 id。累计耗时覆盖以全部有效导入模板而非 Top N 为分母。

6. 耗时覆盖率 = 完整计量模板的历史累计秒数之和 / 全部有效导入模板的历史累计秒数之和。适用指标的分母为零写 UNKNOWN，规则无对应样本的格子写“不适用”；耗时缺权重或来源不明也写 UNKNOWN；无实值不执行。已知公开窗口 29 个模板缺实值，不能拿合成 SQL 补齐。没有授权业务样本写未测，禁止外推节省量。
7. 工具成本分离解析、元数据、计划、执行与核对；不把客户端墙钟当服务端耗时。正例超时、警告、结果不同、越权、隐私泄露、旧路径回退或正例缺必要证据一律不发布。回退只需停止使用新形态或恢复 v0.6.1，不迁移业务表。

### 复杂度复核与止损

- P0 以固定原文为准：不为复现风险参考 SQL 放宽线上准入；P1 复用同一机制，若需另建 DSL、规划器或通用谓词求解器，停止扩展并记录缺口。
- **增量执行**：T22–T24 只跑受影响规则、对应反例与相关旧测试，T25 联调后跑相关真库套件，发布候选才串行完整回归。不得让验收专用脚本进入产品；不按 MySQL 版本重复跑纯离线对照。
- 旧形态无额外 JDBC 请求，新增路径不重复执行样本做一致性校验。新策略不能依靠额外全表核对换取覆盖率；若增加匹配成本而固定能力无增量，该分支不作为交付成果。

### 发布候选命令（已执行，索引复测见报告）

先确认归档 JAR、固定 SOAR 参照及外盘引擎，配置沿用[上版实施计划](2026-12-16-readonly-index-compare.md)。新增脚本及版本参数已接入。 T21 先锁定归档和可接受的参照构建，T26 由同一个收集脚本的 --soar-only 阶段生成并核验参照产物；缺失任一阶段不得给出通过。

```sh
B=benchmarks/business-sql
A="$B/auto-optimize"
./mvnw -o package
python3 -m unittest discover -s "$B"
python3 -m unittest discover -s "$B/parity"
python3 "$A/collect_automatic_v062.py" --soar-only --output target/soar-v062.json
./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
python3 "$B/operations/evidence.py" > target/operations-v062-summary.json
python3 "$A/collect_business.py" --runs target/business-v04 --output target/business-v04-summary.json
python3 "$A/collect_group_page.py" --runs target/group-page-v05 --output target/group-page-v05-summary.json
python3 "$A/collect_index_v06.py" --runs target/index-v06 --output target/index-v06-summary.json
python3 "$A/collect_dual_index.py" > target/dual-index-v061-summary.json
python3 "$A/dual_coverage.py" > target/coverage-v061.json
python3 "$A/collect_automatic_v062.py" --soar target/soar-v062.json --runs target/automatic-v062 --output target/automatic-v062-summary.json
python3 "$A/tool-overhead.py" --baseline-version v0.6.1 --baseline "$MPA_V061_JAR" \
  --candidate target/mysql-plan-advisor-0.1-SNAPSHOT.jar --output target/tool-overhead-v062.json
```
