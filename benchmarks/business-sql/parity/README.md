# 固定版 SOAR 全功能对照与补齐计划 · 2026-12-05

**[当前同构建验收与发布判断](../acceptance/2026-12-12-ddl-locations/README.md)**：183 项有 workload 入口，固定版另有 5 项未启用或无操作。下方四表为改动前基线，并非当前缺口。

最新进度：[DDL 证据和直接回调](../acceptance/2026-12-12-ddl-locations/README.md)；[上次同构建回归](../acceptance/2026-12-12-workload/README.md)；[格式化、列标签和终止符](../acceptance/2026-12-12-surface/README.md)；[JOIN 的 OR 合并](../acceptance/2026-12-12-or-joins/README.md)；[外连接别名与同构建验收](../acceptance/2026-12-12-join-edges/README.md)；[自连接联合索引与字典改写复测](../acceptance/2026-12-12-self-join/README.md)；[索引实测与同构建回归](../acceptance/2026-12-12-index-effects/README.md)；[成员子查询的双版本对照](../acceptance/2026-12-12-subquery-reference/README.md)；[OR 写语句及 UNION 预览](../acceptance/2026-12-12-or-writes/README.md)；[IN 与 UNION 排序边界](../acceptance/2026-12-12-membership/README.md)；[静态别名规则对照](../acceptance/2026-12-12-aliases/README.md)；[SELECT 组合改写与同构建回归](../acceptance/2026-12-12-select-projections/README.md)；[COUNT 的外连接与分支](../acceptance/2026-12-12-count-blocks/README.md)；[采样阈值与上限保护](../acceptance/2026-12-12-sampling-budget/README.md)；[写入来源展开与目标补列](../acceptance/2026-12-12-write-projection/README.md)；[注册示例、隔离规则及双版本同构建验收](../acceptance/2026-12-12-registry/README.md)。下文保留最初实施基线。

**结论：不能宣布 SOAR 全支持。** 82 类语句是语法入口的分母，不是诊断、改写或索引的分母。本次对照 [XiaoMi/soar 固定提交](https://github.com/XiaoMi/soar/tree/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b)，不用 master、不按规则说明猜行为。本地按本次实测的 workload JAR（SHA-256：`9da9660e4414bb4943b3c9135414e6b9284d17cd306b96fa307bf72c91165b3a`）及对应源码盘点。本文件是实施与验收基线，不是新版本发布报告。

下表与四份 CSV 的入口分类是**实施前冻结基线**，用于复现差距，不是当前发布计数。[当前逐项入口表](current-entrypoints.csv)另列每一行的当前分类、限制和验收标准。当前已接入哪些入口、覆盖哪些夹具、还有哪些限制，见[实施记录](IMPLEMENTATION.md)。接入不等于与上游逐项一致。

|逐项清单（每行有具体退出条件）|workload 已有入口，可能仅子集|仅 SDK 有入口，可能仅子集|缺失|上游未启用/空操作|
|---|---:|---:|---:|---:|
|[诊断注册编号](diagnostics.csv)：125|122|0|1|2|
|[改写注册名](rewrites.csv)：23|1|17|2|3|
|[索引建议行为](indexes.csv)：21|9|9|3|0|
|[动态诊断、配置、组合与直接函数](dispatch.csv)：19|2|11|6|0|

**如何读表：**前三列指“当前从哪里能得到这种行为”，不是“已逐项通过”。同一项只按最外层可用入口归类，列内标明仅 SDK 的变体、兼容别名和限制。workload 包括离线与显式在线两条路径；默认不会开数据库。索引与动态表按观察得到的行为拆分，是本项目验收键，不是上游声称有 21/19 条规则。各表有关联，不相加算覆盖率。历史测试线索不是新测试通过的声明。

**语句入口复核：**[103 个语句入口样本](balance-controls/statement-diagnostics.json)的完整诊断编号集合和等级已对齐固定 CLI；其中含同类型的不同语法，不代表 103 种类型，也不证明线上建议等价。

**启发式样本核验：**[349 个输入的最终编号集合与严重度](oracle-policy-levels.json)全部一致；本批 21 个非零上游位置均有[同起点原文证据](diagnostic-location-offsets.csv)。这批输入实际命中 106/125 个注册诊断，不等于所有规则及所有位置已经通过。

[按注册项查证据](measured-offline.csv)：诊断和改写分别统计。对[90 个改写输入](rewrite-cli-offline.json)，38 个完整候选完全相同或词法匹配；另有[10 个独立控制](rewrite-single-controls.json)覆盖原回放缺少单规则输入的五个注册名。上游空操作、仅格式变化、语义差异和缺元数据不混算为优化成功。188 项已有入口或标明上游未启用/空操作，**尚不能发布全支持结论**。

**12 例真库复核：**对上表中“上游离线确有改写、本地离线无候选”的全部 12 例，逐条保留原始 SQL，在合成数据上用打包命令复测。每版均有 10 例生成候选且三方结果一致，2 例原语句有错，未计为改写通过。五个 OR → IN 经程序实测均未减少扫描行数。参见 [8.0.20](dual-mysql/8.0.20-metadata-rewrites.json)、[8.0.44](dual-mysql/8.0.44-metadata-rewrites.json)。

**11 例词法差异的去向：**4 个恒真条件的上游改写会改变结果，显式兼容预览才重现它，默认保留原语义；7 个 DML 路径预览在两版 MySQL 上返回与上游相同的投影，但不是原写语句的等价替代。见[实施记录](IMPLEMENTATION.md)及上面的逐项对照。

### 实施前基线与几个容易误判的缺口

- 逐项比对注册表：126 个诊断键含一个成功哨兵 OK；扣除后 125 个。23 个改写名包含三个原样返回项。检查脚本直接从固定归档重建集合。固定版回调、CLI 最终报告、以及直接 SDK 函数是三种不同的参照物。
- **诊断：**这次用实际 JAR 的 workload 回放 [349 个上游静态断言输入](workload-default.csv)，109 个不同编号在相应阳性输入上有同码且带原文位置的输出；另用 [14 个本地正反控制](workload-controls.csv) 证明 7 个不同编号在默认边界可达。其余 6 个归入 workload 的项为指纹 CLA.012、在线 ARG.003/GRP.001/CLA.016、以及用 SUB.001/CLA.007 表达的 JOI.006/KEY.008。后两项**不是同码通过**。ALT.002 仍缺有序批诊断；单条 digest 或已有 mergeAlter SDK 不能替代。JOI.003/004 默认未启用；实验性外连接函数与默认报告分别验。
- [既有 SDK 回放](../soar-static-replay.csv) 是另一批结果：339 MATCH、2 MAPPED_MATCH、4 MISS、4 UNSUPPORTED。349 行不是 349 条规则；部分断言允许多个编号。新回放只记默认 workload 的定位结果，336 个输入的上游配置为默认、13 个不是，不能把异配置直接比成成败。测试用固定占位 fingerprint 只用于 SQL span 回放；指纹规则单看[正常化指纹回放](../soar-workload-current.csv)。本次未用这些数字外推业务命中率。
- **分派陷阱：**LIT.004 的直接函数有行为但注册回调是 RuleOK；TBL.008 注册的是字符集回调，不是直接调用的排序规则回调；COL.007 要分 CREATE 静态与 ALTER 后字典；CLA.005 要分序数/常量与 WHERE 已固定列。元数据二次分派以 [HeuristicCheck](https://github.com/XiaoMi/soar/blob/c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/advisor/index.go#L1027) 实际返回编号为准。各分支分别建夹具，不能靠一次同码命中盖章。
- **改写：**workload 的 SOAR 对应项是受约束的 or2in；返回候选，不等于自动证明更快或等价。现有 YEAR/DATE 优化不是本表中的项目。17 项需接出 SDK；standard 和 delimiter 缺作为独立改写的入口。mergealter 是批路径；sub2join 函数有实现，即便简介写“暂不支持”也必须补。innull、or2union、join2sub 只验不改变输入，不造三个新优化。groupbyconst 函数有行为但未注册，单列 P19，不能默认删 GROUP BY。[冻结的 90 个改写断言](../soar-rewrite-replay.csv)：1 字面相同、28 词法匹配、22 不同、21 需要字典、17 无候选、1 拒绝；都不是“等价率”。按[差异明细](../soar-rewrite-triage.csv)逐个关闭。
- **索引：**workload 在线能给出部分表/有序列/前缀，SDK 已有离线提示、隔离采样、已有键审查和 DDL 预览。缺的是整条建议链路，不能用“返回非空数组”验收。上游 IDX.nnn 多为运行时编号，和重复键名错误 IDX.001 会重名，用操作类型、物理表、列序和来源匹配。已有[无环境输入](../soar-noenv-index-inputs.csv)不是有字典或真实统计验收。
- 上游语法高亮、Markdown 皮肤、日志采集、Percona 全工具集不作为这三类功能的分母；会改变诊断/候选的开关、过滤、去冲突、字典、执行计划、采样和批顺序**都在范围内**。

### 实施顺序（按切片交付）

|阶段|变更与依赖|完成证据|
|---|---|---|
|T0 固定裁判与报告契约|锁定提交、配置、官方 CLI 及直接函数调用器；每个用例记录输入来源、SQL/指纹区别、参数、数据库版本、sql_mode/字符集/排序规则、DDL/索引与数据快照。建 fixtureId → 上游原始/最终结果 → 本地 SDK/workload → diff。|四张表每行关联正反 fixtureId，区分默认、显式开关、上游空操作；执行两遍只允许已列出的不稳定字段变化。|
|T1 诊断对齐|在现有 AST 和 Finding 上补缺；先修 4 MISS、4 UNSUPPORTED 并复核 2 个映射，再做二次分派、P15/16/17。ALT.002 仅接受有来源和顺序的脚本旁路，聚合样本缺顺序返回原因。|逐编号通过 D；输出原始码、兼容码、严重度、定位及抑制原因。回归 82 类，并验证 digest 排名、调用数、累计耗时不受审核结果影响。|
|T2 把现有改写接到 workload|复用已有改写序列，不另建一套引擎。先接无字典的规则，再接字典型和批处理；补 standard/delimiter、组合次序及 P19。危险或改变语义的候选作为**可显式请求的完整预览**，不执行。|23 行逐项过 R；90 行逐条有判定，不能以“有 SDK 函数”结项。用户能直接从程序取完整私有 SQL、证据与无法改写的原因。|
|T3 索引建议贯通|先无库与在线字典，再接 SDK 统计、去重、DDL 预览、schema 扫描；最后补 I19–21。虚拟字典先用固定快照/有序 DDL；确需重放只用一次性实例，不在源连接建测试库。|I01–21 逐项过 I；特别对照等值与范围列次序、已有索引、临时表遮蔽、采样权限和替代键是否已安装。|
|T4 动态证据与验证|以 T0 契约接传统计划规则、错误、可选 profile/trace；按 T2 产生的候选类型扩展验证器。保留 workload 按累计耗时排序的既有入口，候选失败不丢原始诊断。|P01–19 每行有 workload 端到端结果或该运行环境不适用的证据；计划估算、实际测量、验证拒绝是三个字段。|
|T5 发布验收|在专用 MySQL 8.0.20 与 8.0.44 对同一快照运行上游和本项目；固定配置及身份、脱敏保存结果并复测默认零额外执行。|四表逐行附版本、fixture、命令、结果及差异；有可用上游行为仍只在 SDK、仍缺失或无差异证据，不能发布“全支持”结论。|

### 每行共同门禁（与 CSV 最后一列同时满足）

**D · 诊断。** 对当前行只改一个触发条件，断言命中、不命中以及其他独立规则仍保留；覆盖阈值之下/等于/以上、作用域和元数据缺失（适用时）。分别对照上游回调与最终 CLI 的编号、严重度、去冲突和配置。验证 SQL span 对应原文、指纹证据标来源、计划路径可解析；仅能解析语句、仅有无关告警、仅有原因文本都不算命中。无直接阴性夹具的行明确标“需补”，不能跳过。兼容编号可作为附加字段而不重复给建议。

**R · 改写。** 每行均测试单规则启用、禁用、不适用、再次执行、组合次序；比完整 SQL、列标签和操作语义，不用空格/大小写差异冒充失败或成功。区分等价优化、只读预览、显式改变语义、上游无操作。可验证 SELECT 在同一稳定快照上比按类型的结果多重集（含 NULL 与重复）、有确定 ORDER BY 时另比顺序。非确定排序加 LIMIT 不宣称等价。DDL/写操作的行为验收由**测试夹具**在一次性实例检查结构、约束、受影响行及副作用，不给生产 workload 新增执行任意 SQL 的权限。需要人工确认的上游行为须能产生带风险说明的显式预览；“一律拒绝”不是兼容。上游本身会改变结果时保存最小反例，标为语义差异，不计严格等价通过。

**I · 索引。** 一项至少一份可获益的 schema/SQL 和一份已有键或无效候选对照；对 schema、物理表、绑定块、有序列、方向/前缀、ADD/DROP 动作及原因逐字段比较。可用字典/无字典/权限不足区分。测试环境可以为候选建立索引并复测，报告先注明是否实际建索引；默认只给建议。不承诺每次耗时都下降。名称后缀和编号可不同，不能因此掩盖列序、唯一性或索引对象差异。

**V · 程序直接出结论。** workload 的文本和 JSON 给出每个候选、原/新普通计划、节点位置、结果一致性、实测扫描行数的来源/单位、交错多轮的耗时与样本数。区分 statement rows_examined 与迭代器 rows × loops，不能用估算行数、返回行数或节点相加替代实际扫描。指标取不到就输出 unavailable 及原因，不填零。报告默认脱敏，完整 SQL 只写显式指定的私有输出。示例原因：无具体样本、未绑定参数、无有序脚本、缺字典、需要显式接受重复行、非只读、指标不可用、超时。输出阶段和机器码，不依赖人工解释。

**发布硬条件。** 默认不运行 EXPLAIN ANALYZE、不改借用连接状态；校验失败零 JDBC；取消阻塞仍能独立废弃连接。每个适用的固定版行为都有本项目的 workload 入口与正反例；同版本同条件在上游可做而本地做不到，记 OPEN，不用“安全降级”盖章。上游空操作、版本确实不提供的可选观测、明确非等价的预览分别统计，不能挪入等价通过数。不宣称对任意 SQL 已数学证明等价。

### 复核与复现

本轮只做清点与无库 CLI 回放，没有重跑 MySQL，也没有实现上述缺口。归档 SHA、注册项、源位置、349 条样本身份与新边界对照可离线核对。在本目录运行（archive 为 GitHub 该提交的 tar.gz，java 使用能运行项目的 JDK）：

```sh
python3 replay.py /path/to/soar.tar.gz /path/to/mysql-plan-advisor.jar --java /path/to/java
python3 check.py /path/to/soar.tar.gz
```

读表顺序：先看某行“入口状态”，再看“实现边界”，最后按“逐项验收”跑正反例。只有最后一步的原始产物才是发布证据。

实施进度与实际回放数据见 [实施记录](IMPLEMENTATION.md)。

### 有序结构演进的两种独立对照

- `SoarParityIT`：先在无 JDBC 的打包 workload 中选检查点，再由测试管理员在一次性 MySQL 中逐条实施同一 DDL。对比同一步原生 SDK 从真实数据字典得到的整个候选（不只是数量）。这能检验结构投影，不是 SOAR 行为等价证明。
- `PinnedSoarVirtualOracleIT`：可选的固定二进制验收，必须显式设置 `MPA_SOAR_ORACLE`；测试校验 SHA-256，只使用自己创建的来源/测试两个容器，不接受外部 DSN。来源账号只有 SELECT。以单独的指纹锁定最后一条 SELECT，对比 SOAR 虚拟环境在变更之前、添加索引之后和删除索引之后的输出。复现命令：`mvn -o -Pit -Dit.test=PinnedSoarVirtualOracleIT verify`，需同时提供上面的二进制变量并连接专用测试 Docker。

用同一个打包 workload 重放已脱敏的上游观测（不连库）：
```sh
python3 verify_fixed_projection.py dual-mysql/8.0.20-upstream-projected.json /path/to/mysql-plan-advisor.jar
python3 verify_fixed_projection.py dual-mysql/8.0.44-upstream-projected.json /path/to/mysql-plan-advisor.jar
```

### 诊断规则：默认样本之外的阳性和阴性

用同一固定 SOAR 和打包 JAR，分别运行 `check_scope_controls.py SOAR_BINARY JAR --thresholds`、`--unmasked`、`--inactive`（可用 `--java JAVA` 指定运行时）。前两组验证所列规则的最终编号和严重度，第三组只验证不应报告的编号。报告中的空数组不算阳性。不能把某个编号出现过解释为其所有 SQL 分支均已兼容。

- [34 条阈值边界](threshold-controls.json)：比较阈值上下与相等时的实际输出，包括同一语句中多个 IN 谓词的遍历顺序。
- [7 条替换忽略列表的对照](unmasked-controls.json)：不忽略 COL.011，忽略 SUB.001，分别检验 NULL、JOI.006 和仍然有效的 JOI.002 冲突，以及函数比较左右侧。
- [10 条预期不出编号的对照](inactive-controls.json)：区分上游不发出的编号、已注册但回调不返回此编号，以及需要 ALTER 元数据而非 CREATE 文本的规则。
- `python3 positive_coverage.py CORPUS_JSON` 以 125 个注册编号为分母，校验三份报告来自同一 JAR，分别计算默认语料阳性、与显式配置用例的阳性并集。不计阴性、不将需要库的项目记作漏实现。

当前构建的两套离线回放按功能键汇总于[离线验收余额表](acceptance-balance.json)；使用范围及复现方式见[实施记录](IMPLEMENTATION.md)。

- `RecursiveCommonIndexIT`：确认 **mysqlqa** Docker 的虚拟数据盘在外盘后，设置已固定摘要的本机 `MPA_SOAR_ORACLE`，执行 `mvn -o -Pit -Dit.test=RecursiveCommonIndexIT verify`。没有设置变量时测试跳过，不能据此验收。每个 MySQL 版本分别使用来源和临时容器；合成 sakila 仅用于索引对照，不是完整 Sakila 性能基准。原样读取固定输入 47、48、66、67、69、73；另设非空索引建议阳性对照。比对程序保留索引名、列序、前缀长度和重复次数；上游错误、目录不完整或无法识别的 DDL 不算一致。逐条报告位于 `target/recursive-index/<version>/run-*/comparison.json`。

## v0.6.2 固定改写离线门禁

在仓库根运行，使用 [rebuild-oracle.sh](rebuild-oracle.sh) 产生的重建件，输出文件须不存在：

```sh
python3 benchmarks/business-sql/parity/soar_v062.py "$MPA_SOAR_ARCHIVE" "$MPA_SOAR_ORACLE" \
  target/mysql-plan-advisor-0.1-SNAPSHOT.jar --output target/soar-v062.json
```

历史入口仍默认只接受原构建。新脚本核验归档、源码文件、Go 构建信息和重建件完整摘要，先按同一开关、双 DSN 关闭、无字典模式重放 90 条。逐项比对[原构建 stdout、退出码和分类](rewrite-cli-offline.json)，再对照[后续 Java 发布摘要](../acceptance/2026-12-12-ddl-locations/rewrite-inputs.json)。两份历史证据不是同一 Java 构建，不能互换。任一差异中止，不修改历史期望。

另核对 23 项生命周期和 58 项显式兼容预览。前 13 项与 90 条重叠；其余来自 JOIN 20 条和子查询上下文 25 条。sub2join 使用冻结的带字典回调输出，重建件只负责 standard 格式化，不将无字典 CLI 当作该回调。inputSha256 一律为 SQL 数组的紧凑 JSON 摘要，不是实值授权散列。UNCHANGED 表示两侧均确认不改写，不能当成生成成功。historicalLedger 按分类和键核对 188 项，保留历史构建的观察；82 类语句审核另计。离线结果不代表当前构建的数据库语义、签发或性能验收。
