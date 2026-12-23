# v0.6.3 实施计划：SOAR 多列 OR 与正向 IN 的自动验证

2026-12-23 · 待审核，未开始编码。以[详细设计](../specs/2026-12-23-soar-automatic-v063.md)为准。基线 [v0.6.2](https://github.com/geekHypnos/mysql-plan-advisor/tree/v0.6.2)，目标为自动比较覆盖增量，不是新增 23 条规则。以下命令和文件是实施约定，未执行的新能力不能算已通过。

**顺序**：T27 先跑旧包，冻结差异 → T28 单表 OR → T29 正向 IN → T30 双入口与拒绝测试 → T31 三版本复算。每步先写失败测试、最小改动、跑相关回归并独立提交。T27 未过不做新入口。B = benchmarks/business-sql，A = B/auto-optimize，Java 包前缀 advisor。JDK 21+，沿用 Maven Wrapper、JSqlParser、JUnit、Jackson、Testcontainers；不新增生产依赖。

## T27 复测 58 个固定输入，先分清缺代码还是缺证据

- [ ] 核对 [v0.6.2 逐例结果](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/automatic-v062-summary.json) 的 SHA 与 MPA_V062_JAR。发布只提供源码，旧包须来自本地验收归档；若仍在 target，先验哈希并移存到不会被 clean 覆盖的本地归档位置，再配置环境变量，禁止入库；SHA 不符停止，不拿当前源码重新打包冒充。核实固定 SOAR 归档和重建件，沿用 B/parity/soar_v062.py 的提交、输入、开关、输出分类、23 项生命周期及原有摘要校验。离线只跑一次，不按 MySQL 版本重复跑。
- [ ] 以 A/automatic-v062.tsv 为唯一原文目录。其 go720 等记录中的 joinKeys 是历史分组提示，不是单表执行入口，按新旧包分别路由。新增 A/automatic-v063.tsv 只记增量 id、预期入口/原因、结构 id、预期标签/类型/行袋与必要的合成变体；不复制原文。沿用 B/replay_rewrites.py 的固定源码提取逻辑读取 13 个 go 输入，不从文件名猜行号；尤其 725/730 不在现有同名 13 例 JSON 中。其余按两个 direct 文本逐行读取。区分紧凑 JSON 数组指纹和原 SQL UTF-8 授权散列；分号、空白和大小写原样核对。
- [ ] 新增 B/test_automatic_v063.py，验证 13+20+25 唯一、原版 8/11/39、三来源不重计、混入合成行或少一例报错。go738/742/746 归一组，go734 独立；semi9/25 一组，semi12 独立；semi1/2/4/17 不以别名数量刷分。输出旧版已测、原未测但可测、旧版拒绝、缺证据及首个原因，缺计量不可填零。
- [ ] 旧包基线：go OR 跑默认 rows，项目 JOIN 试 joinKeys 及原清单已有入口；semi 跑 semi、semiKeys，星号和否定保留明确拒绝；having 跑 groupFilter。按同形态最多 10 条分批，单独命令各自预算，不增加业务命令 Top 上限。用现有 AutomaticShapesIT 的打包 CLI 调用与隔离 MySQL 8.0.44 先预演；旧版 rows 可含 SQL 的输出仅留本地私有目录。无权、超时、故障不能标记为旧版不支持。T31 再按三版各自新旧结果计差集。
- [ ] 沿用 A/automatic-v062.sql 原夹具。A/automatic-v063.sql 仅补 city(country_id INT, col INT, col1 TINYINT, col2 INT)，含 (1,1,1,9)、(2,NULL,9,2)、(3,2,3,1)、(3,2,3,1)、(4,NULL,NULL,NULL)、(5,8,9,9)、(NULL,7,1,NULL)。按列证明不同整数域。子查询沿用 t1、t2；单独变体增加外层重复、内层空集、全 NULL、混合多值，不覆盖历史行。
- [ ] 独立手写期望：上述 city 的 go720 返回 [1,2,3,3]，go734、738、742、746 均为 [1,2,3,3,NULL]。另加仅 col1=3 命中且 col2 不匹配的变体，防止漏项被相同结果掩盖。原子查询夹具中 7 条正向目标都只返回 [1]；至少再测一个内层含 2 的数据集，区分漏值和重复放大。每条记录标签与 JDBC 类型。不得以候选自身输出生成期望。

**退出**：冻结 58 条去向和新增结构，列出已有路径是否可复用。若 go 原文或新增结构下限不成立，先复审，不临时换题。不得把拒绝改成成功、把旧版缺日志算作新能力。

## T28 多列 OR：复用同一次规则匹配

- [ ] 在 core/OrToInTest、OptimizationCandidatesTest、新增 OrKeysTest 先测五个原文。默认 rows 的既有同列行为不变；多列不能因本次更新在旧命令、双库或回放里静默执行。先确认 OrToIn.candidate 已生成哪些候选，缺的是类型证明、签发还是解析。
- [ ] 新增包内 OrKeys，挂到 AutomaticShape.Kind.orKeys、expanded、构造预检、refs、definitionIssue、alternatives、parseGenerated。显式分支，不让现有 groupFilter 的兜底 else 接管新形态。仅对本形态复用 CheckedRowQuery 的持久定义与宽度保护；校验完整 WHERE 为纯等值 OR、直接投影、项数与列数限制。不得修改 OptimizationCandidates.sameInteger 让所有入口放行。
- [ ] 从 inspectAutomatic 现有 SqlRules.Matches 取唯一匹配，复用 span 和已绑定的 Term；以 TableUniqueness.fits 逐列校验整数字面量，使用同一匹配的 OrToIn.candidate 或现有报告候选，不能两次生成。按首次出现列序复核 Q1 的每组列、原字面值与次数、单项保留、组间 OR、投影及尾部。若单表预检需要借用已有解析结果，避免再次解析 Q0。无证明只返回原因。
- [ ] 边界：2/16/17 项、1/2/3 列、重复值、可空列、不同宽度、无重复列、未知域、TINYINT 127/128、UNSIGNED 255/256、负数、文本/数字混用、IS NULL、不等式、额外 AND、子查询、别名和多表。注入跨组挪值、漏列、OR 改 AND、增 LIMIT、改投影，均不能签发。go725/730 不执行候选。
- [ ] 验证：`./mvnw -o -Dtest=OrKeysTest,OrToInTest,OptimizationCandidatesTest,JoinKeysTest,AutomaticShapeTest test`。通过后提交本步，不修改旧版冻结文件。

## T29 semiKeys：只补三个内层形态

- [ ] 更新 core/SemiKeysTest.fixedInputs 逐行表格：在原 #6/#22 上增加 #1/#2/#4/#9/#12/#17/#25；其他 16 条保持拒绝。#17 同时查旧 semi，若可测计旧能力。不要将 go508 的星号替换成 id 充作原例。
- [ ] SemiKeys.scope 将外层 WHERE 必需与内层可缺分开；构造、prove、build、verify 四处同步处理空过滤。保留既有 AND 分支；仅增加同内键两等值 OR、同内键正向整数 IN。MembershipJoin.filter/groupedKeys 已有输出逻辑，优先直接复用，不拓宽兼容回调。不得对 NULL 调 conjuncts、对 IN 强转 BinaryExpression、把 OR 拆成 AND 或新做 OR→IN。
- [ ] 分别检查内、外列真实存在及所属别名；源列与内键同域同符号，过滤每个常量在域内。Q1 按内键去重且唯一连接，外层不加 DISTINCT；无过滤 Q1 不得凭空增加过滤。用既有 SelectGuard 复解析，逐节点复核，严禁通过拼接未审查的原文片段回避校验。
- [ ] 正反例：IN 长度 1/2/16/17、OR 值序颠倒、重复值、NULL、NOT IN、非同键、外层残余 AND、隐式相关、别名遮蔽、投影别名冲突、错误操作符、星号、聚合、LIMIT。注入漏 GROUP BY、过滤移到外层、改 ON、删值、改标签。双测外层重复与内层重复，不只检查行数。
- [ ] 验证：`./mvnw -o -Dtest=SemiKeysTest,AutomaticShapeTest,GroupFilterTest,JoinKeysTest test`，另跑现有 MembershipJoin 相关测试。要求v0.6.2 已支持路径在三个 MySQL 版本均无退化。

## T30 双入口、报告和安全

- [ ] 检查 cli/Main、WorkloadCommand、WorkloadTarget、AutomaticComparison、AutomaticReport、core/MysqlAdvisor 的枚举分派及帮助。确保 orKeys 和 semiKeys 都使用 expanded 受限路径，SOAR 名分别为 or2in、sub2join。本地规则码与诊断同源，不能将不认识的规则默认解释成半连接。旧 rows 默认语义、输出和 JDBC 请求数不变。
- [ ] 扩展 AutomaticShapesCliTest：同一实值经 compare、授权 workload 生成一致候选与位置；固定读数下决策一致。混合模板保持累计耗时排名，拒绝项不阻塞下一项。无授权、未绑定、伪造映射、跨库、锁语句、超长 SQL、Top 11、replay/dual 组合先拒绝；校验文本/JSON/错误输出不带哨兵，私有文件拒绝覆盖和符号链接。
- [ ] 复用 AutomaticShapesIT.issuance 和代理 JDBC：未签发、篡改、另一连接、重复消费、临时表遮蔽、证明失效、断连均拒绝。核对无候选零业务执行、完整成功 18 次，超时不迟到提交，计数截断或过期无赢家。完整预算和判定沿用[设计 §3](../specs/2026-12-23-soar-automatic-v063.md#3-入口安全及报告)，不加二次全表比对。
- [ ] 验证：`./mvnw -o -Dtest=AutomaticShapesCliTest,AutoOptimizeCliTest,AutomaticTrialsTest,WorkloadDeadlineTest,WorkloadCompareTest,DualIndexCliTest test`。CLI 错参退出 2、执行失败非零、完成但无收益不是错误；业务命令不得新增对 SOAR 二进制的依赖。

## T31 同构建真库验收及交付

- [ ] 先修测试兼容点：原 AutomaticShapesIT 会断言 semi9 被拒绝。保留 0.6.2 历史 TSV/摘要与旧包预期，新包仅按增量清单覆盖该行；避免旧矩阵与新矩阵双计。同一批不得以首条记录的旧入口替代不同样本的基线。新增 city 与必要的 t1/t2 变体须在旧矩阵结束、变更数据分布前后明确隔离，确保两包读同一状态。
- [ ] 复用 AutomaticShapesIT 三版参数化套件、外盘预检、只读授权和管理员审计，不加容器编排或重复启动数据库。额外正例做小表人工行袋、空集、NULL、重复行和有界规模对照：city 加十万行不匹配值，t2 加十万重复键；另有索引/无索引实验仅用夹具管理员。约束每个结果不超过预算，变体按同结构计一次。首轮失败原样保存；必要时同构建整组三版重跑，禁止挑轮次或替换单例。
- [ ] 在 A/collect_automatic_v062.py 上增量扩展，保留历史读取和既有断言；新版本输出独立路径。将固定 69 行、30 个已试、旧 SHA、go 前缀推断有序、旧包有 order 即全部视为成功等假设改为按版本清单检查。仅有完整轮次、结果一致且归属可靠才算旧/新可测；rows 若有多个候选，核对目标规则与实际签发，不借其他候选记功。
- [ ] 复算 8 对原始计数、中位数、胜次、推荐、明显回退、误推荐，校验 runId、版本/镜像、JAR/源码/夹具摘要、原文与候选身份、两入口一致性。增加脚本反例：漏行、跨轮、重复结构、错列、错误 winner、调换来源、伪造扫描和客户端时间冒充。证据不完整不报收益；真实业务样本、固定输入和合成数据分别统计。
- [ ] 每版至少 4 个新增非空结构，其中 2 个来自固定上游；12 个目标逐条完成两入口验证，旧 7 锚点与 13 正例不回退，合法拒绝保持，错误推荐为零。分列 13/20/25 的双向差集、未试、兼容预览、计量和原因。附原文与候选的脱敏计划、实测行数及服务器时间，不设最低推荐数。
- [ ] 工具开销脚本追加 v0.6.2 归档身份与 [冻结报告](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-shapes-v062/tool-overhead-v062.json)；旧模板请求、覆盖与决策不退化。P95、批耗时、峰值 RSS 任一增加超过 15% 时整组复测并解释，仍超限阻断。更新中英文 README、REFERENCE、差距表、日期化验收报告及本计划；不推送或发布，另行确认。

### 最终回归顺序（拟执行）

先验证外盘挂载、mysqlqa 两块虚拟磁盘真实路径和专用 socket，沿用 v0.6.2 的旧包、SOAR、tmpfs 环境。只用本地固定镜像 8.0.20、8.0.44、8.4.4；任一条件不满足就停止，不回落默认 Docker。以下新增的 --v063、目录和版本参数在 T31 实现。全量仅在联调通过后串行运行一次，新 target 不混用历史证据。

```sh
set -eu
B=benchmarks/business-sql
A="$B/auto-optimize"
J=target/mysql-plan-advisor-0.1-SNAPSHOT.jar
test "$(shasum -a 256 "$MPA_V062_JAR" | cut -d' ' -f1)" = 151b36b8ccfa187fcc3aeb353192275688211038c834b3b9637977beb890a2fe
./mvnw -o package
python3 -m unittest discover -s "$B"
python3 -m unittest discover -s "$B/parity"
python3 "$A/collect_automatic_v062.py" --soar-only --output target/soar-v063.json
./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
python3 "$B/operations/evidence.py" > target/operations-v063-summary.json
python3 "$A/collect_business.py" --runs target/business-v04 --output target/business-v04-summary.json
python3 "$A/collect_group_page.py" --runs target/group-page-v05 --output target/group-page-v05-summary.json
python3 "$A/collect_index_v06.py" --runs target/index-v06 --output target/index-v06-summary.json
python3 "$A/collect_dual_index.py" > target/dual-index-v061-summary.json
python3 "$A/dual_coverage.py" > target/coverage-v061.json
python3 "$A/collect_automatic_v062.py" --v063 --soar target/soar-v063.json --runs target/automatic-v063 --output target/automatic-v063-summary.json
python3 "$A/tool-overhead.py" --baseline-version v0.6.2 --baseline "$MPA_V062_JAR" --candidate "$J" --output target/tool-overhead-v063.json
```

保持既有 21 套 45 项集成身份与所有负控，新增场景不冒充新增套件。结束后仅停止本轮启动且无其他任务的 mysqlqa。交付只包含源码、测试、文档和白名单摘要，不含 JAR、原始执行记录、凭据或个人路径。
