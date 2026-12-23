# v0.6.4 实施计划：逐项核对 67 项、优先修复有效缺口

2026-12-23 · 审核修订版。以[详细设计及逐项正反例](../specs/2026-12-23-soar-effective-v064.md)为准。B = benchmarks/business-sql，H = B/parity，A = B/auto-optimize，Java 包前缀 advisor。沿用 Maven Wrapper、JUnit、Python 标准库和 Testcontainers，不新增生产依赖。

顺序：T32 锁定基线 → T33 复核证据 → T34 诊断 → T35 索引 → T36 改写 → T37 分派 → T38 同构建验收。若 T33 已发现语义错误、错表或越权，立即优先处理对应编号，不等待常规顺序。每个任务先复现，确认问题再做最小补丁；无需修改的编号只记录证据。不要按编号创建 67 个类、脚本或提交。

先处理错结果/错表/越权/误推荐，再补 JOIN、子查询、范围及复合索引、必要 workload 入口，最后处理告警和格式。仅在 T38 运行完整版本矩阵；此前使用定向测试。复用原收集器和 CSV，不新建台账、引擎或证据服务。

## T32 锁定参照、必要模式和工作范围

- [ ] 在独立干净 Git 检出验证 v0.6.3 标签和源码身份；对照[原摘要](../../../benchmarks/business-sql/acceptance/2026-12-23-automatic-v063/automatic-v063-summary.json)及 H/current-entrypoints.csv。复用 soar_v062.history / summary 校验固定 SOAR 归档、重建件与历史账本。未核验的参照不用于对齐结论。
- [ ] 用原 effective.rows 按 category + key 取恰好 67 个 PARTIAL，逐类断言 diagnostics 7、indexes 21、rewrites 20、dispatch 19；另 116 个已验证项保留回归。仍排除 JOI.003、JOI.004、innull、or2union、join2sub。禁止只校验数量；缺失、重复、跨类替换、停用项混入都失败。
- [ ] 以设计矩阵及 CSV 最后一列并集为验收合同，逐行为正反例全部通过才可升级，事先记录各编号必须通过的入口和模式、固定配置、期望差异及反例。按已有样例引用，不复制原始 SQL。固定上游没有注册入口的行为只能在对应回调模式比较。每个必要模式明确要求离线、打包命令或真库。
- [ ] 冻结 20 条已测 ID：go218/222/226/720/734/738/742/746、join1/12/14、semi1/2/4/6/9/12/17/22/25。保持固定 58 条和 11 条额外合成记录分离。新样例只列增量；不把本轮新跑的旧包计为新能力。

**退出条件**：形成从原摘要派生的 67 行工作视图，每行能追到既有实现、测试或明确的证据缺口，无需维护新清单。归档缺失只暂停有关比较；不拿新打包文件冒充旧包。

## T33 复核 67 项现有证据，决定是否改代码

- [ ] 先写 B/test_automatic_v063.py 回归：旧摘要仍可读；v0.6.4 新路径不再依赖旧版固定状态。用固定输入检查“只改状态字段”“离线当真库”“替换旧 JAR”“正反缺一”“两个模式一成一败”“重复来源刷分”“未知当零”“旧成功项回退”均不能通过。
- [ ] 在 H/effective_v063.py 中分离既有身份校验和本版结论。复用 direct_controls、remaining_controls、metadata_controls、attach_rewrites 的实际输出；保留旧校验入口，新增本版调用只传需要的证据，不复制整套脚本。不以文件存在、测试名称或手写布尔值判断通过。
- [ ] 对照 H/check_diagnostic_pairs.py、acceptance_balance.py、check_rewrite_lifecycle.py 和 direct/replay_*。早期 check_live_indexes / check_live_dispatch / check_live_rewrites 如绑定旧哈希、目录或旧版断言，只复用适用的断言，不删除身份检查。定位每一条“上游预期—本地实测—差异”，未跑标未知。
- [ ] 区分三种动作：行为满足但缺证明→补测；可复现错误或缺失→先红后绿修原模块；上游风险或明确不适用→用反例证明，给限制和安全替代。SDK 已有而必要 workload 路径缺失，优先接原入口，不重写算法。按原编号冻结本版必修、仅补测、需要复审三组。
- [ ] 对上一轮 116 条隔离正反例复跑。若出现差异，不得把该项从 183 项分母移除。原 67 项的新增验证、实际修复、此前已支持但仅补测按设计互斥归因；验证率分母 183、闭环率分母 67。

**退出条件**：每个任务都有明确样本和可判定标准；未证实缺陷不会触发大规模重构。先完成离线测试，真库相关结论留到对应任务和 T38。

## T34 诊断：7 项

- [ ] ARG.003、GRP.001：查 core/ComparisonReview、SqlRules、ColumnResolver。覆盖同名列、同表不同别名、混合类型、GROUP BY 名称冲突和 OR 反例。检查编号、级别、查询块、证据位置、元数据缺失原因。
- [ ] CLA.016、COL.007：查 UpdateKeyReview、MutationReview 和真实字典路径。覆盖复合主键读写差别、LOB 阈值和缺权限；只读元数据，审计无 UPDATE 请求。DDL 声明检查不强制连接。
- [ ] ALT.002、LIT.004、TBL.008：复用 WorkloadOrderedDdl、有序目标和文本回放；对照相邻同表 ALTER、顺序未知、终止符及表级/列级排序规则。区分注册输出与直接回调，默认路径不新增执行。
- [ ] 运行 `./mvnw -o -Dtest=ImplicitComparisonTest,FixedGroupingKeyTest,UpdateKeyReviewTest,OrderedDdlTest test`，再跑对应实际 workload 正反例。借用连接同名临时表、目录失权、缺定义不得误报。

**退出条件**：7 项逐条有正反结果；局部回调不能替代已声明的 CLI 或真实元数据模式。

## T35 索引：21 项，优先防止错误建议

- [ ] 第一批 I03–I10、I14：在 IndexAdvisor、IndexPredicate、MutationIndexSources、WorkloadIndexAdvice 和 WorkloadIndexSummary 复核物理表、范围、连接方向、子查询、分组排序与已有键。逐一断言 I04 前导通配、I05 ON/USING 与三类连接、I06 UNION 分支、I09 四类读侧。用自连接、联合索引左前缀、跨库同名和索引不可见反例验证。ARG.003 与 I10 共用同一元数据夹具，但分别断言诊断与建议。
- [ ] 第二批 I01、I02、I11–I13：复用 OfflineIndexHint、IndexSampler、IndexWidth。无字典提示不得伪装已审查；可空唯一键与复合键不能直接套单列捷径。核对采样请求次数、阈值和行格式、字符集、不可索引类型和前缀字节，不新建统计服务。
- [ ] 第三批 I15–I21：现有命名、ExistingIndexReview、SchemaIndexReview、IndexNameHistory、OrderedIndexProbe。断言完整建议可解析、名称冲突、目标与顺序、保护约束、分页不全及有序 DDL 演进。只预览，不从采样排名推断变更顺序。
- [ ] 运行 `./mvnw -o -Dtest=IndexAdvisorTest,IndexCoverageEvidenceTest,IndexNameHistoryTest,OrderedIndexProbeTest,WorkloadIndexSummaryTest,WorkloadSamplingTest,WorkloadSchemaIndexesTest test`。按需扩展 RecursiveCommonIndexIT、IndexBudgetIT、UniqueSamplingParityIT、PinnedSoarVirtualOracleIT。区分固定回调文本、可用的物理建议和实测收益，不能用命中某索引替代正确归属。

**退出条件**：9 + 5 + 7 项分别核对。错表、错误删键提示和未授权字典写入阻断；缺统计仍能说明不确定性。

## T36 改写：20 项，不扩大默认执行

- [ ] 先复核 or2in、sub2join、having、countstar、star2columns、insertcolumns、distinctstar。复用 OrToIn、OrKeys、SemiKeys、MembershipJoin、GroupFilter、CountStar 和既有列展开。重放 NO_LOCAL_CANDIDATE 四项的真实元数据分支；核对外连接、空集、重复行、公共列、不可见列、生成列和标签。另测混合域 OR、内层 DISTINCT/GROUP/LIMIT、INSERT SELECT 与 REPLACE。原文结构只匹配一次，独立复解析候选，签发失败零候选执行。
- [ ] alwaystrue、rmparenthesis、standard、delimiter：重放词法和布尔表达式边界，检查第二次处理稳定、位置不漂移、无参数丢失。不引入新的表达式解释器。
- [ ] dml2select、orderbynull、unionall、dmlorderby、mergealter、innodb、autoincrement、intwidth、truncate：核对未启用、显式启用、拒绝、必要的风险确认与二次处理。三项 NO_OUTPUT 须回看固定源码或回调；unionall 确认也非等价；mergealter 比终态、选项、索引属性和中间失败，不以文本相似替代语义。不得把风险预览接到自动实测。
- [ ] 运行 `./mvnw -o -Dtest=OrKeysTest,SemiKeysTest,GroupFilterTest,AutomaticShapesCliTest,WorkloadRewriteTest test`。复用 MetadataRewriteParityIT、SelectEffectsIT、FixedAlwaysTrueIT、DmlPreviewParityIT、AutomaticShapesIT。先对发生变化的形态做 8.0.44 定向测试；无变化则复用整轮结果。

**退出条件**：7 + 4 + 9 项逐例给出完整候选或拒绝原因。无法证明等价、固定行为不安全、适用范围不足、无实测、无收益分开。新增自动执行分支须有安全证明、反例及两入口实测，否则保留预览。

## T37 执行分派：19 项

- [ ] P01–P06：复用 WorkloadPlan、计划解析器和 glossary 回放，固定同一计划节点路径，核对P03/P05 首行、单行、多行及 >= 边界、单字段变化、字段缺失、阈值和解释输出。
- [ ] P07–P14：复用 PlanDispatchIT、WorkloadProfiling、WorkloadTrace、目录扫描和故障注入。逐项对照开关、SQL 请求序列、同会话采集、权限失败、截断、超时和清理。支持矩阵按 MySQL 版本区分；无法使用不能显示为成功。P09 区分合法未支持与语法错误；P10 等只在既有隔离合成夹具制造错误。
- [ ] P15–P19：复用策略、冲突、配置、步骤和 groupbyconst 回放。确认忽略与黑名单不跨编号污染，P16 逐对和多对抑制，P18 按注册序核对输入、拒绝、重新绑定和最终准入，第二次改写不越过确认；P19 默认不启用。
- [ ] 运行 `./mvnw -o -Dtest=WorkloadPlanTest,WorkloadTraceTest,PlanRulesTest,JsonPlanParserTest,WorkloadRewriteTest test`，补齐缺失的请求审计和开关反例。

**退出条件**：6 + 8 + 5 项逐一核对。每个需要在线的模式可追到真实请求记录；不支持、未授权、未请求、未命中与执行失败能区分。仅测试替身不能提升为真库验证。

## T38 验收、报告与停止条件

- [ ] 基线文件与本版输出分目录。保留 MPA_V03_JAR、MPA_V04_JAR、MPA_V062_JAR 供旧夹具使用；新增 MPA_V063_JAR 仅用于本版旧包对照。旧包必须匹配归档 SHA，不覆盖现有 AutomaticShapesIT 对 v0.6.2 的固定断言。按变化的实际入口比较 v0.6.3，不拿旧两版的差值算本版新增。
- [ ] 在 A/tool-overhead.py 追加已冻结的 v0.6.3 对照身份与 corpus，仍按既有阈值和重测方法。A/collect_automatic_v062.py 复用既有计量核对，新增本版汇总入口，保持历史命令兼容。测到虽少检查行但更慢的 case 时不能误推荐。
- [ ] 仅在外盘独立 mysqlqa、两个虚拟磁盘、专属 socket、tmpfs 和本地固定镜像全部核验后启动；不回落默认 Docker。单一候选包串行验收 8.0.20、8.0.44、8.4.4。历史双版专用校验如实标双版；未执行的第三版不声称已测。
- [ ] 冻结并记录源码、候选 JAR、SOAR、夹具、模式、版本和 runId。跑全量 Java、两组 Python、原 21 套 45 项 IT 及必要增量；复算旧业务、分组分页、索引、双库、自动实测和成本。失效计数不得用客户端时间补齐。失败保留首轮，查因后只允许同构建完整重跑受影响套件及其全部版本，不拼接单例；反复不稳定暂停交付。
- [ ] 交付 B/acceptance/日期-soar-effective-v064/ 下的脱敏 README、由现有摘要导出的逐项差距和必要测量摘要。同步中英文 README、REFERENCE、H/IMPLEMENTATION.md。报告含 67 项转移、183 项总账、未完成编号/首个反例/下一步、原始样本和合成样本分母、误推荐与退化。只交源码、测试、文档和白名单摘要；不含私有 SQL、凭据、绝对路径或 JAR。发布需另行确认。

### 复现顺序（拟执行，不是测试结果）

先在隔离环境配置归档与固定 SOAR；沿用[上一版完整命令及前置检查](2026-12-23-soar-automatic-v063.md#最终回归顺序复现命令)，以下为关键检查，新增收集参数在 T33/T38 实施后写入最终报告。

```sh
set -eu
B=benchmarks/business-sql
A="$B/auto-optimize"
git rev-parse --verify HEAD
test "$(shasum -a 256 "$MPA_V063_JAR" | cut -d' ' -f1)" = 89737985befe1367d5af072c5fb8c63894478e65bcd953e06304b24a27c6f7e9
./mvnw -o package
python3 -m unittest discover -s "$B"
python3 -m unittest discover -s "$B/parity"
PYTHONPATH="$A" python3 -c 'from index_lab import verify_engine; print(verify_engine())'
./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
python3 "$B/operations/evidence.py" > target/operations-v064-summary.json
```

**完成定义**：67 项有逐项结论和证据缺口说明，原 116 项无回退，正常有效行为及必要入口缺口全部闭环，独立复算通过。对有意保留的差异注明何时可重审；若核心安全能力仍缺失、必要参照不可核验或发现关键错误，报告阻断，不降低门槛。不以“全部等价”替代实际交付清单。

### 执行记录（首轮离线，未发布）

- T32：已复核 v0.6.3 标签、旧 JAR 摘要、固定 SOAR 归档与重建件，矩阵逐项比对 67 个唯一身份；58/11 分母分离，原 20 项由归档逐 ID 校验。
- T33：新入口见 H/effective_v063.py 的 --offline-v064；保留旧版校验。重跑 116 项正反对，按本次实际回放区分固定预期、CLI、SDK 及模拟会话。离线状态不是最终结论。
- T34–T37：完成首轮差异修复、回放与反例；未勾选的合同仍待逐项确认。BETWEEN 和 filtered 新例先失败后修复，混合 OR 与方向性连接测试原实现通过，未另写算法。
- T38：新收集参数 --v064；成本脚本使用 --baseline-version v0.6.3。单元测试与旧版对照详见[阶段报告](../../../benchmarks/business-sql/acceptance/2026-12-23-soar-effective-v064/README.md)。外盘缺失，不回落默认 Docker，不用历史真库报告代替本次验收。

### T32–T38 追加真库复核

以上为原检查清单，不以全勾选表示 SOAR 全等价。以[验收报告](../../../benchmarks/business-sql/acceptance/2026-12-23-soar-effective-v064/README.md)及其逐项摘要为准。剩余 64 项中 56 项补齐验证，I05/I06/I09/I21 和四项改写仍保留限制。采样夹具只改一次性参考库，原断言不变；全套重跑与性能复核单独记账。
