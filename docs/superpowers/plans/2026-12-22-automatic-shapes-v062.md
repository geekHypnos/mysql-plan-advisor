# v0.6.2 实施计划：JOIN、相关子查询与复杂分组

2026-12-22 · 待审核，**全部任务尚未实施**。[详细设计](../specs/2026-12-22-automatic-shapes-v062.md) · [上版基线](https://github.com/geekHypnos/mysql-plan-advisor/tree/v0.6.1)

目标不是增加三个枚举值，而是证明旧版不能安全处理的 SQL 能由程序完成“诊断 → 签发完整候选 → 同快照核对 → 用实际读数决定是否推荐”。固定三条规则，每条最多生成一个候选。未通过单项安全门禁的规则不得出现在发布版可执行入口。

## 依赖、目录与提交

T21 冻结基线 → T22 JOIN → T23 EXISTS → T24 GROUP → T25 两入口接线及保护 → T26 三版验收。三项规则共用既有机制，不先写抽象层；发现重复且有第二个调用者才提取。T22–T24 新枚举必须先由 CLI 拒绝，直到 T25 同时打通证明、私有输出、脱敏和预算。每步先写失败用例、记录失败原因，再实现、聚焦回归、git diff --check、独立提交。若中间提交可被 SDK 调用，生成物也必须受完整证明，不能保留临时绕过口。

- 基线 b00ca1b，独立 Git 检出，分支 codex/automatic-shapes-v062。禁止从父目录提交；本计划未授权推送、打标签或发布。
- 下文 core、cli = src/main/java/advisor 相应包；同名测试及 mysql 在 src/test/java/advisor。B = benchmarks/business-sql；A = B/auto-optimize。JDK 21+、Maven Wrapper、现有 JSqlParser/Jackson/JUnit/Testcontainers。类名为落点建议，不按文件数验收。
- 复用 v0.6.1 已验收包作为离线和真库基线，SHA-256 必须为 `da908a8c3de2ca7e4914f1d70da70a39137a27376585f02b2852563ebee6cbc8`，运行时用 MPA_V061_JAR 指向本地归档，禁止纳入 Git。比较旧版最接近的既有形态，不能用“旧版不认识新枚举”冒充新增能力。
- 不扩多参数、双库、DDL、索引自动安装或额外结果采样。旧形态样本及断言不改成宽松断言；必要时另增同 SQL 的新入口正例。

## T21 冻结样本、旧能力及指标

- [ ] 阅读 AutomaticShape、GroupPush、ColumnResolver、AutomaticComparison、AutomaticTrials、OptimizationDecision、WorkloadOnline 和现有测试。列出所有 Kind switch、business/restricted、生成物复核、公开报告、replay 和 dual 准入点。先运行下列基线测试。
- [ ] 新建 A/automatic-v062.tsv、automatic-v062.sql 与 B/test_automatic_v062.py。SQL 只用合成数据，列至少覆盖 orders(id,tenant_id,state,created_at,amount,active)、tags(tenant_id,k,region_id,active)、regions(id,tenant_id)。复用旧夹具的构造方式，但不改旧表布局。固定 id、来源、模板标识、实值 SQL、形态、最接近旧形态、前提、预期阶段/原因、结果预言、候选数量、规模与分布。文件散列、固定 seed 与每版行数在跑前核对。
- [ ] 每类至少 4 条不同结构的应准入样本和 6 条反例（合计至少 30 条），每类至少一条规模样本。正例和反例分开统计；同一 SQL 的 NULL、冷热、分布、版本及不同入口是场景，不重复算新增模板。正例若已被旧版自动签发，转为兼容样本并补足真实增量。不要只用缩短的 toy SQL；优先复用或最小扩展历史用例。
- [ ] 冻结旧包运行结果：joinKeys 对 join/join3；existsKeys 对 exists（复用 business-v04 的 extra、multiple，原形态保持原拒绝）；groupRange 对 group2。已支持的 join/self/outer/semi、旧分组等值、无候选和旧双库例独立回归。旧基线与候选用相同 DDL、数据、权限、输入、版本和预算；旧版“拒绝/未知”不记为 0 ms。
- [ ] 小数据手写预期类型、标签与含重复和 NULL 的行袋；大数据用固定生成公式独立求预期数量、关键分布和结果，不以 Q1 输出作为 Q0 预言。先证明测试能发现错误候选，再做实现。产品命令不接受测试预言或用户指定的 Q1。

验证：`./mvnw -o -Dtest=AutomaticShapeTest,BusinessShapeTest,GroupPushTest,AutomaticTrialsTest,WorkloadCompareTest test`；`python3 -m unittest discover -s benchmarks/business-sql -p test_automatic_v062.py`。验收点：冻结清单、重复 id/缺参/漏原因检测、旧包 SHA 不符拒绝。

## T22 joinKeys：复合连接与局部日期范围

- [ ] 在 core/JoinKeysTest 和现有作用域测试先写四组正例：双键两表；三表第二条边连第一表；DATE 来自后加入的表；日期前后有额外整数过滤且 ON 两端反向。补右表与左表同名日期列、左侧日期非法但目标列合法、跨租户重复、NULL 和闰日 23:59:59.999999。三表每条边分别验证可见范围。
- [ ] 在 AutomaticShape.businessJoin/edge 周边复用 ColumnResolver.inspectSources。只对新形态拆顶层 AND，保存每条边有序键对与 WHERE 中唯一日期节点。用 definitionIssue 证明连接域、过滤常量和日期列；不修改 join3/self/outer 的语法。验证 validDates 精确定位，最多一次，错误表或保留未证明列即失败。
- [ ] 复用 SqlRules 的同次命中与 SqlRewriter.range。仅新形态把“谓词等于整个 WHERE”的守卫细化为“对象、块号和跨度均为选中节点”；验证替换前后缀、括号以及重解析后的连接方向、限定符和全部未动过滤。不按字符串查找日期，也不把其他表列上的同名命中当作目标。
- [ ] 反例：前向别名、同侧等式、同一复合边接两个先前表、重复键、ON 含 OR 或日期、外连接/USING/NATURAL、同表重复、整数符号差异、未限定列、两个可改日期、TIMESTAMP、无效日期和 9999-12-31。单独注入删掉租户条件或误改别名的候选，必须在业务执行前被拒。

验证：`./mvnw -o -Dtest=JoinKeysTest,QueryScopeTest,ColumnResolverTest,AutomaticShapeTest,BusinessShapeTest test`。通过条件：DDL 与 AST 证明齐全才产生唯一完整 SQL；原连接重复数和日期外谓词不变。

## T23 existsKeys：带内层过滤的复合半连接

- [ ] core/ExistsKeysTest 正例：单键加等值；单键加范围；两键无额外条件；两键顺序交错、反向书写且带两个内层过滤。真值表至少覆盖外键/内键任一分量为 NULL、内侧同键 0/1/N 行、同键合格与不合格并存、同 k 不同 tenant、外层投影重复及内表为空。
- [ ] 在 AutomaticShape.exists/semiTarget 旁增加受限分支。按绑定块分出相关等式与内层本地项；验证列域与常量。构造先过滤、按完整元组分组、逐键等值回连的唯一目标。原文范围诊断、改写和证据复用同一键对列表。检查目标内层 GROUP BY 顺序、过滤项、ON 对应关系、外层投影、无新增表；不得只比 physicalTables 集合。
- [ ] 拒绝：NOT EXISTS、NOT IN、嵌套或多子查询、无关联、外层过滤混入、内表别名遮蔽、复用同一键、非等值关联、<=>、分组/聚合/LIMIT、星号和保留别名冲突。测试替换器故意漏租户、丢过滤、去掉 GROUP BY、加入外层 DISTINCT、错配两键；测试注入不能变成产品开关。
- [ ] EXPLAIN 中原始半连接和派生物化不能强行一一对应；验证节点各自存在，未能配对时仍可比较整句实测，不能输出伪造的节点收益。

验证：`./mvnw -o -Dtest=ExistsKeysTest,BusinessShapeTest,ColumnResolverTest,AutomaticTrialsTest test`。通过条件：正例逐行袋一致，错误实现均被生成物复核或独立结果预言识别，旧 exists/semi 契约不变。

## T24 groupRange：多键分组中的整数范围下推

- [ ] core/GroupRangeTest：一个下界、仅上界、双边半开、双边闭区间加其他键等值和 COUNT 门槛。验证有/无既有 WHERE、保留/移除 HAVING、NULL 组、COUNT(nullable)、SUM 全 NULL、空表及没有满足范围的组。
- [ ] 在 GroupPush 复用 groupBindings、terms、列域、受限聚合、GroupedHaving.splice 与目标复核。旧 group2 仍只接等值。新分支只保留一个键的上下界及其跨度，交集用 BigInteger 判断；不要实现通用谓词推理器。范围端点原样移动，不做 SQL 常量加减。
- [ ] 边界：>=7 AND <=7、>7 AND <8、无符号最大值、越界常量、已知等值落在区间内/外、部分冗余、完全冗余。全冗余、空交集给明确 skip，零候选零业务执行；不要生成恒假替代。已有等式不丢失。
- [ ] 拒绝：范围跨两键、同侧多界、非分组列、浮点、别名与物理列冲突、ORDER/LIMIT、OR、聚合别名、ROLLUP、SUM 谓词、COUNT 门槛未投影。反例注入 >= 变 >、误移聚合、遗漏 WHERE、调换投影；核对列标签、类型及 NULL。

验证：`./mvnw -o -Dtest=GroupRangeTest,GroupPushTest,GroupedHavingTest,AutomaticShapeTest test`。通过条件：移动仅改变过滤位置，不减少任何保留组的输入行；优化器自动下推时允许无收益。

## T25 接通两入口、输出和安全门禁

- [ ] core/MysqlAdvisor、cli/Main.Compare、WorkloadCommand、WorkloadTarget、AutomaticComparison、AutomaticReport、WorkloadOnline 逐点核对。新值加入受限、私有、业务形态分支；显式拒绝新值与 replay/dual 的组合。无需引入新的运行器。核对解析、签发、测量、文本与 JSON 整条链路。
- [ ] 新建 cli/AutomaticShapesCliTest：同一条 SQL 经单条 compare 和已授权 workload 得到相同规则、候选、拒绝理由；用固定读数断言同决策，真库不要求不同运行的耗时/结论逐字相同。混合模板保持累计耗时原排序，非法项不阻断合法项。缺授权、指纹代实值、目标串改、连接参数注入、跨库、占位符、锁、超长输入及输出路径不安全逐项拒绝。
- [ ] 代理 JDBC 校验请求清单：快照、持久定义、元数据锁、日期证明、普通计划、获准样本、同会话计数、回滚关闭。无授权/非法 SQL 零业务请求；先验形态失败不打开连接。无候选零实测；完整单模板 18 次，默认 Top 10，整批 ≤180 次，不含辅助请求；新形态 --top 11 退出 2。总限 120 秒、语句 5 秒、10000 行及 2 MiB 边界、解除阻塞后无迟到提交、cancel 卡死仍可 abort。原单库及双库请求序列不增加。
- [ ] 给 AutomaticTrialsTest 和判定测试补：Q0 漂移、Q1 错一行/一重复/一标签、告警、计数事件错属、某一轮缺失、空集、实际检查行增多、5/8 与 6/8、绝对 1 ms、相对 10% 等号、只快但检查行增加及明显回退。区分检查行持平可过、增加不可过；缺测不补零。失败不得保留 winner。
- [ ] 对公开文本、JSON、stderr、失败路径植入表名、列名、常量、连接、账号、私有 SQL、异常哨兵；仅新建私有报告可取 Q0/Q1，拒绝覆盖和符号链接，密码与数据行从不输出。公开报告要有计划路径、数字、规则位置、原因和下一步。逐个验证参数错误、执行失败、正常无收益和部分失败退出码，沿用旧命令约定。

验证：`./mvnw -o -Dtest=AutomaticShapesCliTest,BusinessShapeCliTest,GroupPageCliTest,WorkloadCompareTest,AutomaticTrialsTest,WorkloadDeadlineTest,DualIndexComparisonTest,DualIndexCliTest test`。安全、结果或隐私失败阻断 T26。

## T26 三版本真库验收、计量复核及交付

- [ ] 新建 mysql/AutomaticShapesIT，按 8.0.20、8.0.44、8.4.4 各一个参数化测试。复用 IndexLabFixture.engine 与 MysqlTestFixture 校验外盘 mysqlqa 两盘、Docker socket/挂载、回环地址、本地固定镜像与临时数据目录。任一条件缺失停止，不改默认 Docker、不拉取替代镜像。仅测试管理员建夹具、授权、注错及审计；CLI 只拿只读账号，测试结束查无残留会话。
- [ ] 每版每类至少 4 个新增模板跑满并取得正确结果，其中至少一条 ≥10 万行基表、有偏斜和重复值、非空且计数完整；结果规模不超过预算。清单所有正例跑打包 CLI，至少每类一个同时经单条和 workload 复测。每类至少一条反例做真库拒绝，另测临时表、权限过大、计数被撤销和连接中断。计量负控及故障注入独立，不覆盖正常读数。不能通过调小数据、放宽阈值或挑最快轮弥补失败。
- [ ] 保存本地 target/automatic-v062 每版 runId、镜像、同一 JAR/源码/清单散列、场景与请求数、私有 SQL、类型化核对状态和逐轮计数。仅本地短期保存私有文件，不保存密码或结果行。A/collect_automatic_v062.py 独立校验 8 对读数、中位数、胜次、阈值和 winner，不能只信 Java 汇总。篡改版本、id、JAR、顺序、行数、缺测、错结果与伪推荐必须使收集失败。禁止跨运行补格。
- [ ] 更新 B/operations/evidence.py 只新增套件身份，原 20 套件 42 项独立保留；若无其他新增套件，预期合计 21 套件 45 项。旧 controls/extended/business-v04/group-page-v05、索引矩阵、双库矩阵、公开 29 指纹、固定 SOAR 对照按原口径核验。沿用 v0.6.1 工具开销脚本，新增归档版本散列校验，不替换旧基线。旧模板无额外 JDBC 请求、无覆盖或结论回退，P95、批耗时、峰值 RSS 任一上升超 15% 则整组复测并解释。
- [ ] 按下方命令串行验收，最终记录到 B/acceptance/实际日期-automatic-shapes-v062/；更新 README 中英文、REFERENCE、缺口清单及实施状态。报告只含白名单字段，记录未测项和失败原因。禁推 JAR、原始 SQL、连接和原始日志；正式发布另行确认。

### 统一口径

1. 三个来源分开：冻结合成清单、公开 QAN 窗口、获授权业务。每个来源、版本、形态列出 N、入选、获准实值、形态准入、签发、测满、结果一致、完整计量、推荐及首个阻断原因。N 是该来源窗口的全部有效模板，不是 Top N；按来源窗口和 checksum 去重，无 checksum 的合成集使用冻结模板 id。多版本、多次运行及两入口不累加。结构变体必须有不同 AST 骨架，不能换字面量刷数量。负控单列，另报全清单分母，不删掉失败的预定正例。
2. 新增可测模板 = 新版结果一致且计量完整的模板集合减去旧版同集合；同时列出反向差集，不能净额掩盖回退。新形态固定清单每版至少 12 个不同结构完整正例；缺计数只可出现在声明的负控。推荐率另按非空、结果一致、计量完整的模板计，0 推荐可接受，必须解释是计划未变、成本回退或门槛未达。每形态给出至少一份前后计划与检查行/时间对照，不推断生产收益。
3. 耗时覆盖率 = 完整计量模板的历史累计秒数之和 / 全部有效导入模板的历史累计秒数之和。无权重、分母为零或来源不明写 UNKNOWN；无实值不执行。已知公开窗口 29 个模板缺实值，不能拿合成 SQL 补齐。没有授权业务样本写未测，禁止外推节省量。
4. 工具成本分离解析、元数据、计划、执行与核对；不把客户端墙钟当服务端耗时。超时、警告、结果不同、越权、隐私泄露、旧路径回退或正例缺必要证据一律不发布。回退只需停止使用新形态或恢复 v0.6.1，不迁移业务表。

### 计划中的最终命令（尚未执行）

先确认归档 JAR、固定 SOAR 参照及外盘引擎，配置沿用[上版实施计划](2026-12-16-readonly-index-compare.md)。新增脚本及版本参数由 T26 实现，非当前版本已支持命令。

```sh
B=benchmarks/business-sql
A="$B/auto-optimize"
./mvnw -o package
python3 -m unittest discover -s "$B"
python3 -m unittest discover -s "$B/parity"
./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
python3 "$B/operations/evidence.py" > target/operations-v062-summary.json
python3 "$A/collect_business.py" --runs target/business-v04 --output target/business-v04-summary.json
python3 "$A/collect_group_page.py" --runs target/group-page-v05 --output target/group-page-v05-summary.json
python3 "$A/collect_index_v06.py" --runs target/index-v06 --output target/index-v06-summary.json
python3 "$A/collect_dual_index.py" > target/dual-index-v061-summary.json
python3 "$A/dual_coverage.py" > target/coverage-v061.json
python3 "$A/collect_automatic_v062.py" --runs target/automatic-v062 --output target/automatic-v062-summary.json
python3 "$A/tool-overhead.py" --baseline-version v0.6.1 --baseline "$MPA_V061_JAR" \
  --candidate target/mysql-plan-advisor-0.1-SNAPSHOT.jar --output target/tool-overhead-v062.json
```
