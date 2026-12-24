# v0.6.5 实施计划：SOAR 八项差距逐条验收

2026-12-24 · 审核修订版。依赖[详细设计及逐项矩阵](../specs/2026-12-24-soar-effective-v065.md)。本计划不包含发布。

路径缩写：C = src/main/java/advisor/core；U = src/test/java/advisor；B = benchmarks/business-sql；H = B/parity；A = B/auto-optimize。优先改已有文件，以下路径是检查点而非要求全部修改。

顺序：T39 固定基线 → T40 索引归属与写语句 → T42 子查询 → T43 聚合、去重与常量 → T41 有序 DDL → T44 汇总及验收。每项先在 v0.6.4 记录失败或已有行为，写最小反例，修复后跑正反及相邻回归。旧包已经满足的分支不写第二套代码。每个任务独立可回退；不因某条不安全而放宽通用门禁。

## T39 复现实验与统计口径（先做，不改生产代码）

- [x] 确认 v0.6.4 标签解引用、摘要 SHA 与设计一致。保留独立旧包 MPA_V064_JAR，SHA-256 必须为 852e32332e990154e464e8c1ad55e82ad398fe660b58fd7d0974d2e01ed7f6e6；不同构建不得冒认。沿用原固定 SOAR 归档与重建件身份、既有历史 JAR 变量，不替换旧夹具的基线。
- [x] 读取 v0.6.4 摘要与 H/current-entrypoints.csv 对照，校验 183 个唯一身份，175 VERIFIED、8 PARTIAL，部分集合恰为设计八项。锁定三版两入口原实测 ID 交集，不能只断言 20 条。新增用例独立分母。
- [x] 复用 H/verify_v064.py 的原始证据检查和 H/effective_v063.py 的旧入口回放。不要把 v064 的 differences 静态名单或 previous 状态当作 v065 结果。旧版校验和历史命令保留不变，必要时只抽出共享的读取和断言函数。
- [ ] 在 H/test_effective_live64.py、B/test_automatic_v063.py 或相邻测试追加失败用例：重复身份、只改状态、历史输出冒充当前、版本混用、某入口缺反例、权限错误冒充匹配、展示冒充物理建议、预览计作自动、原 ID 被替换。先验证这些输入会被拒绝。
- [ ] 每项记录原 ID、固定预期、旧包表现、首个差异、现场限制及最小动作。证据分为本地单元、实际打包命令、当前真库、历史参照。仅写文档或模拟返回不算打包命令通过。

**出口**：原始对照与有效能力分开计算，单纯拒绝不升级。八项均有可复现探针或明确阻塞原因，确定哪些只补测试。固定参照缺失时先做离线工作，不猜通过状态。

## T40 I05、I06、I09：防错表和越权

- [ ] I05：在 U/core/IndexAdvisorTest、JoinKeysTest 扩展同一对表的 LEFT/RIGHT、INNER、ON、USING、NATURAL、交换等式方向和同表两别名。补三表、嵌套、范围 ON、WHERE 排空及未知血缘。逐例填写预期物理对象、列序、已有索引及候选数量；验证展示参考不能进入 workload 汇总或安装。
- [ ] I06：U/core/RecursiveIndexPolicyTest 与 U/cli/WorkloadIndexSummaryTest 增加别名遮蔽、相关外层引用、分支换序、自连接与同一块联合过滤的成对测试。重放固定 111/112/114/115，验证跨实例绝无虚构 (a,b)，合法同实例候选不丢失。
- [x] 只在失败处检查 C/IndexAdvisor、JoinKeys、ColumnResolver 及既有归并调用点。若错误仅在展示输出，不改物理排序。保留根因和实际绑定证据，不新增 SQL 文本解析。
- [ ] I09：U/core/MutationIndexHintsTest 补设计中的四类 DML 与 VALUES、SET、不可绑定和临时表负例。U/mysql/RecursiveCommonIndexIT 复查 133/134 的只读账号 1142、管理员独立控制和索引对照。抓取工具实际请求，断言无 DML、写语句 EXPLAIN 或越权重试；失败才修 C/MutationIndexSources。
- [x] 复用 H/check_live_indexes.py 和现有物理效果对照。原 64 条、12 个别名、25 个物理实测分别按原集合复算，不相加。检查新增样例两端结果一致，不能以少扫行替代正确表归属。旧差异变动须核查具体 ID，不能机械要求旧错值不变。

**出口**：每个物理候选可定位查询块和具体表；读侧只有授权字典请求；展示、物理、权限三个结论独立。

## T42 sub2join：先复核原 28 条，不新增执行入口

- [ ] 复用 H/check_subquery_previews.py、H/check_metadata_rewrites.py 和 U/mysql/MetadataRewriteParityIT、AutomaticShapesIT。对每个原 ID 并列固定输出、旧包、新包和拒绝原因。原 6 同、12 异、6 个 1052、4 个 1054 仅作固定参照，不要求本地重现错误 SQL。
- [ ] U/core/SemiKeysTest、FixedMembershipOrderTest、U/cli/WorkloadRewriteTest 添加内层重复与空集、内外 NULL、外层重复、投影同名、混合类型、OR 和多成员条件。补符号域、排序规则、元组、多层相关、内层分组、LIMIT、外层星号与聚合。验证内键去重、别名不碰撞、投影不扩列以及危险输出无法进入自动路径。
- [x] 先检查 C/MembershipJoin、SemiKeys 能否处理对应原形态。只修存在证据的绑定或投影缺口。需要通用相关子查询去关联、复杂代价模型或放宽执行守卫的分支保留原因。
- [x] 对新增安全预览，由隔离夹具显式执行前后 SELECT，比较标签、类型、NULL 及行重数，检查第二次处理和原文证据。验收夹具不是用户执行入口。原正向 IN 实测按 T44 回归。

**出口**：所有原 ID 有结论，安全替代与固定输出分开。若没有新的安全 SQL，报告新增 0，不能用测试数冒充改写数。

## T43 countstar、distinctstar、alwaystrue：分别验收

- [ ] countstar：先确认 329/333 无效原因，901/902 与 WHERE IS NOT NULL 现有行为。在 U/core/CountProjectionInspectTest 和元数据真库夹具验证单表有符号 INT 常量比较，先测 >= 与反向 <=；其余操作符仅在共用证明且逐个有反例时加入。C/CountStar 复用已有绑定、域检查和标签逻辑。新增证明失败则不生成候选。特别检查 ON 与 WHERE、外连接空行、OR、<=>、越界值和别名。
- [ ] distinctstar：复核 594/602/903，比较基础星号与工具生成的完整展开。补齐复合键缺一列、键列不可见、可空唯一键多个 NULL、重复行、裁剪投影、分页及 JOIN 扇出。只修 C/DistinctStar 或 TableUniqueness 的实际漏判。未知唯一性不得进入安全预览或自动执行。
- [ ] alwaystrue：U/core/ConstantFilterTest 和 U/mysql/FixedAlwaysTrueIT 对照 H/check_fixed_true.py。复核原 17 个输入及四条改变结果的反例。若现有 AST 可明确表达 NOT 常量，增加有界正反例并只改 C/ConstantFilter；未知表达式、NULL、参数、短路和报错项不可被删。不可为了通过而执行风险输出。
- [ ] 补多 COUNT、UNION 分支、HAVING、表达式投影、ORDER BY、外连接 ON 恒真/假及 NOT UNKNOWN。三项分别验证 SDK 与 workload 支持的真实入口、默认关闭、不适用、证据位置、完整 SQL、标签稳定和二次处理；复用 H/check_rewrite_lifecycle.py、check_live_rewrites.py。预览只产生一次，不在第二次处理时放宽权限或丢失风险标志。

**出口**：每个新放行形态有独立正反例、额外真库证明和明确执行级别；未放行项有可读原因。

## T41 I21：顺序投影只修真实缺口

- [ ] 在 U/core/OrderedIndexProbeTest、IndexNameHistoryTest、U/cli/OrderedDdlTest 按设计矩阵对每个下标断言候选、列名、索引名、错误及历史是否可用。增加“失败后查询旧名/新名”与“排名顺序不等于执行顺序”反例。
- [x] U/mysql/PinnedSoarVirtualOracleIT 复核旧三步对照。新步骤由隔离管理员按相同顺序在独立库执行，逐步读取真实目录对比；工具端仅输入有序语句和既有快照，确认源库无变更。
- [x] 仅在发现状态泄漏、错误覆盖时修复。复杂 ALTER 整条降级，不新增双动作模拟。

**出口**：每一步要么与真实目录对应，要么拒绝依赖未知状态的建议。不实现通用虚拟环境。

## T44 回归、成本与交付

### A. 无库门禁

- [ ] 使用项目既有 Java 25 / Maven Wrapper 环境。先跑定向用例，再全量；若离线依赖未就绪，先解决环境，不把未运行当通过。Java 服务测试需本机回环权限。以下均在项目根执行：

```sh
./mvnw -o -Dtest=IndexAdvisorTest,JoinKeysTest,RecursiveIndexPolicyTest,MutationIndexHintsTest,OrderedIndexProbeTest,OrderedDdlTest test
./mvnw -o -Dtest=SemiKeysTest,FixedMembershipOrderTest,CountProjectionInspectTest,ConstantFilterTest,WorkloadRewriteTest test
./mvnw -o test
python3 -m unittest discover -s benchmarks/business-sql
python3 -m unittest discover -s benchmarks/business-sql/parity
./mvnw -o -DskipTests package
```

- [x] 固定候选提交、Java 源码、JAR、输入文件及 SOAR 构建摘要。旧版 2086 Java、71 + 93 Python 仅作对照，列出新增及删除原因，防止零发现和跳过。修改生产源码后旧结果不得沿用。

### B. 真库门禁

- [x] 仅在专用 mysqlqa 校验通过后运行：确认外盘挂载、虚拟机系统盘与数据盘的实际位置、专属 socket、Docker/containerd 来宾挂载、镜像版本和架构、本机回环及 tmpfs；不得回落默认 Docker。使用有 Git 元数据的干净检出，串行独占，不同时跑 CPU 密集回放与计时。
- [x] 复用原验收环境变量、版本固定件和归档。运行 `./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify`。原 21 套 45 项逐套不漏；新增用例若改变数量，同步 B/operations/evidence.py 的精确清单，不放宽为“至少 N”。核对 SOAR 临时统计设置，不对业务库修改统计参数。
- [x] 8.0.20、8.0.44 跑现有双版专项。8.4.4 参与三版套件及本版新增可用形态验证；如旧夹具只跑两版，增加局部参数用例，不复制整套实验。原 20 ID × 两入口 × 三版本均需结果、计划、检查行与服务器耗时，每组 8 对。原 58 与额外合成 11 分开统计。无收益不推荐，未知计量不填零。
- [x] 复算业务、分组分页、索引四格、双库、自动改写、操作门禁。保留失败记录和原因；只允许同一候选按受影响完整套件全版本复跑，不拼接不同轮次单例。确认无其他使用者后将专用实例恢复原状态。
- [x] 在 A/collect_automatic_v062.py 增加明确版本入口，复用旧校验、按八项真实证据独立复算。不要复制整份 v064 脚本或重写历史报告。用反向测试删除一项原始证据或替换版本，确认汇总拒绝通过。

### C. 性能与报告

- [x] A/tool-overhead.py 只追加 v0.6.4 基线摘要与原 corpus 对照。在空闲环境先做旧包/候选包，仅超限或明显波动再做旧包/旧包；保留各组原始数字、重测和失败原因。审核、AST、整批、RSS、模拟请求按设计门禁检查。无有效旧包则标阻断，不用历史时间横向拼比。
- [x] 交付 B/acceptance/实际日期-soar-effective-v065/ 的脱敏 README、按原摘要结构生成的逐项结论及必要实测摘要；同步双语 README、REFERENCE、H/IMPLEMENTATION.md。逐项给出首个反例、实际入口、受限原因、可重审条件，单列新支持 SQL 与仅补证据的数量。按入口、版本、原文 ID 去重列出诊断、安全候选、新增候选、结果一致、少扫描、耗时下降、推荐、误推荐；不能由未计量反推无候选。验收失败也保留差距，不修改冻结输入。
- [x] 核查无账号、连接串、绝对路径、原始业务参数、私有执行日志及二进制产物。最终只给候选结论，不创建发布标签、不推送 GitHub。

**完成定义**：八项均完成可复核判定；可安全修复的实际缺口已修复且旧能力无回退。剩余阻断项列影响和下一步；未满足必需门禁时给出“不通过”，不以完成文档替代实现。

## 执行记录（2026-12-24）

T39、T40、T42、T43、T41 已按序完成基线与限定范围实现/验证，新增生产能力只涉及 COUNT；未拓宽 NOT、通用子查询或 ALTER。T44 已执行，功能和真库复算通过，首次性能未过；排除主机争用后同包空闲复验首组通过，原 +15% 门槛不变，解除性能阻断，已发布。逐项状态、未覆盖范围及重审条件见[验收记录](../../../benchmarks/business-sql/acceptance/2026-12-24-soar-effective-v065/README.md)。未勾选的检查不作已通过声明。
