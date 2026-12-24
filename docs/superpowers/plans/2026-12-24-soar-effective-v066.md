# v0.6.6 实施计划：四项有效能力按实证补齐

2026-12-24 · 已实施 · [验收及限制](../../../benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v066/README.md)。[详细设计及准入矩阵](../specs/2026-12-24-soar-effective-v066.md) · [上一版报告](../../../benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v065/README.md)

C = src/main/java/advisor/core；U = src/test/java/advisor；B = benchmarks/business-sql；H = B/parity；A = B/auto-optimize。以下文件是调查入口，不是必须全部修改的清单。每项先记录原包和固定参照，再用一条失败用例推动最小修复；旧包已支持则只补缺失证据。T45 → T46 → T47 → T48 → T49。不拆新模块、不预建四套验证工具。本计划不含发布。

## T45 锁定基线，识别真正缺口

先冻结设计中的四行合同，固定样本按任务而不是回放成败分类。

- [x] 从 v0.6.5 标签建立独立干净检出，核对设计中的提交、摘要和 SOAR 归档/重建件。单独保存 MPA_V065_JAR，SHA-256 必须为 f738e501521ba89c80a1d77933b4c0c86851be2e110ee4c29f0ba72f8a00ff3a。历史实验仍使用各自的旧包和固定版本，不能把新基线传给旧夹具冒充原包。
- [x] 从冻结摘要真正读取 status 与 effectiveStatus，不用 previous 代替。检查 category + key 唯一且与 H/current-entrypoints.csv 的有效身份一致。固定部分集合为 I05、I06、I09、I21、sub2join、countstar、distinctstar、alwaystrue，有效部分集合恰为 I05、I06、I21、sub2join。核对 175/183 和 179/183，不混分母。
- [x] 复核 H/verify_v064.py 的 reconcile、match65、assess65。它们是历史合同，其中包含固定差异、与旧状态一致断言及限定能力映射。仅复用身份、原始回放和独立断言，不将历史判分链照搬到本版；保留旧命令。若需抽取函数，只在实际出现重复时处理。
- [x] 冻结原 28 条子查询、别名 201–212、递归/目录/物理实验及有序 DDL 检查点。原 20 个实测 ID 从 v065 三版两入口取交集，另核对 go218/222/226/720/734/738/742/746、join1/12/14、semi1/2/4/6/9/12/17/22/25。新增 SQL 有独立身份，不能替换原文。
- [x] 在 H/test_effective_live64.py、H/test_live_indexes.py 和 B/test_automatic_v063.py 等现有相邻测试中覆盖：重复/缺失身份，四项与八项混算，只有展示没有物理键，只有预览没有结果，改变状态未增加证据，旧包/夹具混用，单一版本或入口缺负例，既有能力回退。验证真实合格增量可被接受，避免把数字写死。
- [x] 对每项写下用户入口、原文 ID、旧包实际输出、固定输出、所需模式、首个差异、拟修复点及不做项，附在同一验收记录。若四项只有边界差异，先列结论，不发明新场景凑数。

**退出**：可明确回答哪些需改算法、哪些只需扩充验证、哪些必须保留差异。基线不可信时不得生成升级结论。

## T46 I05、I06：查找侧和查询块共用一组取证

### I05

- [x] 查看 C/ColumnResolver、QueryFacts、IndexAdvisor.prepare 在默认与固定展示模式中如何处理 lookupSide、joinId、Owner。U/core/IndexAdvisorTest、JoinKeysTest、RecursiveIndexPolicyTest 先复现 201–212，记录查找表、别名、块、键列顺序和候选数。对比两种模式，区分策略本身已有的合法差异。
- [x] 增加最少三组可区分的正反例：同边双列 vs 两边不同实例；LEFT 与等价 RIGHT/等式交换；同实例多边、反向复合索引、三表连续或嵌套连接下 ON 的范围条件 vs WHERE 的独立过滤。覆盖 USING、NATURAL、逗号可见范围、遮蔽和已有键，已有用例引用即可。失败时只修定位出的绑定或归并点。
- [x] 在 U/cli/WorkloadIndexSummaryTest 检查展示键不进入物理输出、DDL 或收益计算。确认预览可追溯，受限时给出具体原因，而非“没有建议”掩盖未绑定。

### I06

- [x] U/core/QueryScopeTest、ColumnResolverTest、RecursiveIndexPolicyTest 对比同块 AND、同表两别名、UNION 分支换序、分支内同名遮蔽及跨层相关。用设计中的 customers/orders 或等价夹具，相关正例要求明确哪个内表列可查找，不能仅断言没有外表索引。再测未知派生列/CTE、跨库同名表和已有不兼容前缀。
- [x] 对照 H/check_live_indexes.py 中已有固定分组样本，重点查 114/115 与 145 以后分支。按实例逐项比对物理键和来源；只有可证明等价的物理键才允许去重。严禁仅移除跨块保护、全局拼列或按别名文本合并。
- [x] 复用 U/mysql/RecursiveCommonIndexIT 的目录与真实效果实验：两版分别核对 64 个目录样本、12 个别名、7 个递归控制及 25 个物理对照，保持原集合分离；新增行为在 8.4.4 补局部验证。不要求所有索引均被选中或所有查询均提速。

**退出**：每个实际变化有用户可见的新旧对照、列绑定证据及反例。若绑定无误且只差固定展示，按设计记录独立结论，不改排序骗取一致。

## T47 sub2join：逐条检查原文，优先恢复安全候选

- [x] H/check_subquery_previews.py 读取 references() 并冻结顺序、ID、输入摘要；核对前 3 条和后 25 条的偏移。复用 U/mysql/VerifyReleaseIT、MetadataRewriteParityIT 和 AutomaticShapesIT 中已存在的证据，不把固定回调的输出当作项目生成结果。
- [x] 为 28 个 ID 关联固定参照、SDK、workload 及原自动路径的实际输出或首个拒绝点。对照三版 6 同、12 异、6 个 1052、4 个 1054。区分原文无效、固定输出报错、本地无法绑定、可安全预览、已实测。旧表没有覆盖的路径才追加最小夹具。
- [x] 先查 4–7、20–21 的投影及别名，再查 10–14、23、25–28 的内外层过滤归属。选择至少一组确认有安全漏判的原形态做红绿测试；若没有，给出逐项依据，不编写第二套算法。优先修 C/MembershipJoin 现有受检预览。C/SemiKeys 仅修违反既有合同的问题，禁止自动接收任意预览。
- [x] U/core/SemiKeysTest、FixedMembershipOrderTest、U/cli/WorkloadRewriteTest 覆盖投影别名冲突、外表星号不泄露内列、内键过滤后去重、外表重复保留、同域校验、排序歧义和二次处理。正向 IN 分别测主键、完整可空唯一键直接连接与普通键、部分复合唯一键去重，元数据变更后重新生成；内层局部 OR 保留括号，外层 OR 不放行。复核 NOT IN 空集与 NULL、NOT EXISTS、元组、OR、多成员、隐式转换、分组/分页和多层相关反例；原合法形态不能退化。
- [x] 在隔离夹具验证新放行形态的内表空、全 NULL、混合、重复、外表 NULL/重复与无匹配。比较标签、列序、JDBC 类型、警告、行重数；确定全序比较序列，否则按设计处理。用户只读入口不得执行风险参考。负例同时检查无候选执行或额外 JDBC，候选必须能通过现有语法和绑定复核。
- [x] 报告按原文 ID 计算：旧包已可用、本版新增安全预览、新增自动实测、丢失或更严格拒绝、仍受限。合成案例独立。按各自适用集合报诊断、预览、自动、实测、等价、扫描与服务器时间改善的新旧值和差值，不假设单一漏斗。只满足子集时保持 PARTIAL。

**退出**：28 行可追溯，不能出现“固定输出错误但项目未验证即算成功”，不以空数据单例证明等价。

## T48 I21：同一有序历史逐步比较

- [x] U/core/OrderedIndexProbeTest、IndexNameHistoryTest、U/cli/OrderedDdlTest 保留原四步键重命名，增加或复用历史：表改名再同名新建、DROP 重建、目标冲突；改列名后继续使用组合键，再删其中一列；重复命名或未知动作后再次查询。断言下标、键序、候选与 stoppedAt。查询早期检查点不得被后续失败污染。
- [x] 在 U/mysql/PinnedSoarVirtualOracleIT 或 H/live_ddl_effects.py 选择一处追加固定管理员对照，不两边重复造数据。实际 SHOW CREATE/索引目录与项目按同一快照、同一下标比较。明确数据库不允许与投影未建模两类原因，源库不变。只对真实可复现差异修改 C/OrderedIndexProbe。
- [x] 检查错误后没有继续使用旧字典、未知起点不自动恢复、digest 排名不作 DDL 历史。若上游还有必须依赖复杂 ALTER 的有效样本，保留约束及后续动作，不引入通用 DDL 引擎。

**退出**：每步均有候选变化或具体拒绝，真实目录与输出能够对应，固定历史差异未被隐藏。

## T49 验收与交付

### 定向及无库验证

在项目根使用既有 JDK 25 和 Maven Wrapper。按修改范围选择定向组，最终全量仅跑一次正常流程：

```sh
./mvnw -o -Dtest=IndexAdvisorTest,JoinKeysTest,RecursiveIndexPolicyTest,QueryScopeTest,ColumnResolverTest,WorkloadIndexSummaryTest test
./mvnw -o -Dtest=SemiKeysTest,FixedMembershipOrderTest,WorkloadRewriteTest test
./mvnw -o -Dtest=OrderedIndexProbeTest,IndexNameHistoryTest,OrderedDdlTest test
./mvnw -o test
python3 -m unittest discover -s benchmarks/business-sql
python3 -m unittest discover -s benchmarks/business-sql/parity
./mvnw -o -DskipTests package
```

- [x] 核对 v065 的 Java 2091、Python 73 + 95 作为历史参照，列出本次新增/删除/跳过。不得通过修改原断言、少发现测试或只跑子集达标。固定候选 JAR、测试源码、JVM、输入和参照哈希，后续证据不混用。
- [x] 复用 A/collect_automatic_v062.py 和现有验收函数，增加本版明确入口，不复制整份脚本。冻结身份与实际判定分离，旧版本收集命令仍按旧口径执行。复算四态及两种转移；只有四项中满足所有必要模式的才能计入新增有效能力。缺失数据显式失败，不用 0 替代。

### 真库、安全与性能

- [x] 仅在外盘专用 mysqlqa 上核实系统盘、数据盘、实际 socket、来宾 Docker/containerd、镜像与 tmpfs。无可用环境时暂停，不回落默认 Docker。独立干净 Git 检出、固定历史包、串行运行 `./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify`。原 21 套 45 项逐套保留，新增用例同步精确清单。
- [x] 对 8.0.20、8.0.44、8.4.4 同包执行既有三版回归及新增行为；双版历史专项标明覆盖范围。逐 ID 核对 20 条原文 compare 与 workload 两入口各 8 对结果、计划、实际检查行、服务器耗时和推荐。58 条原文、11 条合成、28 条参考及索引实验不混算。未实测不算收益，禁止客户端时间补数。
- [x] 复核隐私、借用连接不变、参数前置拒绝、超时废弃、临时表遮蔽、无候选越权执行。复算业务、分组分页、索引四格、双库、自动实测和操作摘要。首轮失败留档，同包按受影响完整套件全版本重跑，不拼单例。反复不稳定即暂停。恢复本轮启动的专用实例原状态，不影响其他应用。
- [x] A/tool-overhead.py 仅追加 v0.6.5 基线 SHA、版本选项和已通过的 perf-qualified-v065.json 作为语料与覆盖参照，不能误选最初未通过的 tool-overhead-v065.json。macOS 使用已有 --require-idle，前后三次各 ≥50% 空闲。环境不合格另存报告并暂停；不擅自结束后台进程。保持 63 模板、22 模拟、5 遍预热、16 遍采样、五轮交替，四项门槛均为 +15%，沿用原内置复测。异常才做同包及反向对照，不能用其抵消失败。

### 最终交付

- [x] 在 B/acceptance/实际日期-soar-effective-v066/ 提供脱敏 README 和现有格式摘要，逐项列出：原 ID、用户入口、旧包/新包输出、固定差异、等价或绑定证明、阻断样例、后续条件。对新增行为提供可读的合成 SQL、预期输出和重现方式；同步中英文 README、REFERENCE、H/IMPLEMENTATION.md。
- [x] 交付前核对无本机路径、个人身份、凭据、私有 SQL、原始日志和 JAR。结论分为“验收通过 / 有限制通过 / 阻断”，分别列实际增量与纯补证据，不预测 183/183，不创建 GitHub Release。

**完成标准**：四项均有可验证结论；可安全解决的缺口已修复，新旧反例与回归通过。若仍有实质缺口，不能称为四项全部补齐；任何核心错误或必需证据缺失按设计阻断。
