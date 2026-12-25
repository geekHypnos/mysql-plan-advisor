# MySQL Plan Advisor 缺口清单 · 2026-12-22

[v0.4.0 三版本验收](../benchmarks/business-sql/acceptance/2026-12-13-business-v04/README.md)：受限形态已通过本地验收，[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.4.0)。

基线：[双版本验收](../benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/README.md) · [逐项对照](../benchmarks/business-sql/acceptance/2026-12-12-ddl-locations/evidence-index.json)。下表保留原始差距，最新状态以本页进度表为准。P0 为自动优化主线，P1 为独立数据与发布能力，P2 为按需平台化。编号稳定，后续每项用“状态、提交、通过的测试、报告、剩余限制”更新，未验收不划掉。

## v0.7.1 业务 SQL 与 SOAR 同样本对照（完成受限预览和索引改进，自动推荐未净增）

[设计](superpowers/specs/2026-12-25-business-coverage-v071.md) · [实施计划 T59–T64](superpowers/plans/2026-12-25-business-coverage-v071.md)。[对照报告](../benchmarks/business-sql/acceptance/2026-12-25-business-coverage-v071/README.md)。两个分组计数预览缺口与 30 个固定建议键已补齐。剩余：无授权真实权重及对应快照、缺独立盲测、未出现通过收益门槛的新自动改写；窗口查询方言差异及未逐项核实的语义不得宣称完全等价。

## v0.7.0 业务 SQL 自动优化收益（[离线证据](../benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/README.md)；[订单复现](../benchmarks/business-sql/acceptance/2026-12-25-business-gain-v070/orders.md)）

[设计](superpowers/specs/2026-12-25-business-gain-v070.md) · [计划 T54–T58](superpowers/plans/2026-12-25-business-gain-v070.md)。先固定业务样本和旧版对照，再选一项能带来实测推荐净增的改进。已新增受限 yearCount，普通列 rows 的 YEAR 仍是条件候选，不把预览、合成收益或 SOAR 合同达标当作业务成功。下列历史计划状态以各版验收为准。

## v0.6.2 优先补 SOAR 自动验证（已修订，待复审，未实施）

[详细设计](superpowers/specs/2026-12-22-automatic-shapes-v062.md) · [实施计划 T21–T26](superpowers/plans/2026-12-22-automatic-shapes-v062.md)。以固定 SOAR c12ae96 的 or2in、sub2join、having 为发布主线。复用账本按 188 项更新能力差异，原例 13、历史扩展 45、新增业务结构 N 分列。7 个原文锚点必须实测，每版新增 ≥9 个 SOAR 路径结构且每规则 ≥3。12 个为争取目标；JOIN 日期、正向 EXISTS、整数分组范围可以延期，不冲抵 SOAR 缺口。不新增引擎、平台、组合枚举或双库形态。

## v0.6.0 本地验收通过（T11–T14）

[详细设计](superpowers/specs/2026-12-15-workload-index-lab.md) · [实施计划](superpowers/plans/2026-12-15-workload-index-lab.md)。A09/B06：已接入 --index-summary，跨模板归并只读索引建议，已验证 8.0.20、8.0.44。三版（含 8.4.4）各 15 例已完成四格读对照、建键时间与分配空间核对。五条单连接写入轨迹与独立重算已通过，见[验收报告](../benchmarks/business-sql/acceptance/2026-12-15-index-v06/README.md)。复用核心覆盖结论，单连接写测仅限代表性场景，P99 仅供观察。业务连接不执行 DDL，合成实验不外推生产收益。

## v0.6.1 双库只读对照（本地验收通过，[已发布](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.6.1)）

[验收证据](../benchmarks/business-sql/acceptance/2026-12-22-readonly-index-compare/README.md) · [详细设计](superpowers/specs/2026-12-16-readonly-index-compare.md) · [实施计划](superpowers/plans/2026-12-16-readonly-index-compare.md)。同一隔离实例的两个 schema、一个只读账号和一个新增索引。支持 rows 与 group2 的结果级正反序对照，不额外扫描整表核对数据；按各项结论所需证据分别判断，报告预算、分阶段耗时与覆盖率。结果相同不证明数据分布相同，不外推生产收益。严格全表核对暂缓，不纳入 v0.6.2。

## v0.5.0 实施状态（[已发布](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.5.0)）

[详细设计](superpowers/specs/2026-12-15-group-page-replay.md) · [分步实施与验收](superpowers/plans/2026-12-15-group-page-replay.md)。T8 多键分组与条件去重/冲突检查、T9 复合全序分页与覆盖跳过、T10 最小双样本回放（最多 5 个模板）。[验收记录与剩余限制](../benchmarks/business-sql/acceptance/2026-12-15-group-page-v05/README.md)。A07 不支持任意 HAVING；A08 不替用户补排序列或自动改成游标；A10 只覆盖已授权同结构的两条实值。不计入 v0.4.0 已交付范围。冷热、选择性分层和权重推迟至 v0.8.0；旧路线图有冲突时以本次修订为准。

## 业务查询扩展（v0.4.0）

[业务 SQL 优化方案及版本路线图](superpowers/specs/2026-12-13-business-sql-optimization.md) · [v0.4.0 详细实施计划](superpowers/plans/2026-12-13-business-sql-optimization.md)。v0.4.0 扩展受限实测；后续路线图不计为已交付。

## 当前进度（自动优化与运维扩展分开验收）

[执行说明](../benchmarks/business-sql/auto-optimize/README.md) · [本次验收记录](../benchmarks/business-sql/acceptance/2026-12-12-auto-optimization/README.md)。下面的“支持”均指有约束的查询形态，而不是某个 SQL 大类的全部写法。

|任务|已实现|仍缺 / 有意不做|
|---|---|---|
|A01–04|命令行直接生成、诊断和比较至多三个方案；单条与批量共用同一结果和推荐门槛|不执行任意 AST、外部候选、未知参数或仅用于展示的改写；只支持一个快照，不推断其他参数或环境|
|A05|join 两表内连接；join3 三表内连接；self 两实例内连接；outer 左右外连接保留侧。只改日期谓词|任意连接重排、四表、混合外连接、USING/NATURAL 不自动执行|
|A06|semi 简单正向 IN；exists 单键正向相关 EXISTS；内键去重，保留外层重复|其他相关子查询、NOT IN、嵌套过滤及 LIMIT 仍未开放|
|A07|显式 group：整数键、YEAR/DATE 等值过滤、非空 COUNT 与简单 HAVING|不支持任意聚合、按日期表达式分组、无稳定标签的 COUNT 改写、外连接空值传播|
|A08|显式 page：单非空整数唯一键全序、深分页延迟关联、按顺序验结果|复合排序键及需业务上页游标的分页不自动生成|
|A09|隔离实验工具：日期与分组四格、12 条别名连接、已有键覆盖对照，实测键选择、空间和耗时|只在合成数据测两例写入代价，不接受业务连接或任意索引 DDL|
|A10|公开七天指纹与合成夹具分开统计，保留 Top N 以外及不可测的分母|缺少可授权的真实绑定样本和同源快照，不能给出一周真实节省量|

### 后续工作进度（不计入上一版验收）

[实施方案、操作示例和验收口径](operations-plan.md)。已有自动优化版本与新增运维版本分开记录。固定 SOAR 规则的入口覆盖不代表行为完全一致。

|编号|工作区证据|仍缺 / 发布条件|
|---|---|---|
|B01–03|SlowLogTest 及[三版本真实 FILE](../benchmarks/business-sql/acceptance/2026-12-13-operations/live-file.json)：相邻同连接省略 USE、退出、轮转、坏记录、大小写、参数、分位数、私有 digest 回读|仅支持 FILE 子集；未覆盖 general log、抓包和全部 Percona 指纹语法|
|B04|TrendTest：等长窗口、完整性、调用量和单次耗时拆分|不能自行证明采集连续或改写导致收益；缺授权业务样本|
|B05、C05|AuditGateTest、AuditPolicyTest、verify_ci.py 通过|提供 CI 入口，未替仓库启用强制检查；无可执行插件|
|B06|[三版本共 39 项回归通过](../benchmarks/business-sql/acceptance/2026-12-15-index-v06/README.md)，包括 8.4.4 的打包命令与自动比较|8.4 仅验证 Community 8.4.4，含该版合成实建索引实验|
|B07|[v0.2.0 已发布](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.2.0)，提交 c7c1a3d，远端 1636 个文件对象逐项一致，无 JAR|运维扩展见 [v0.3.0](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.3.0)，同样仅发布源码和脱敏证据|
|B08|五类命令可给出意图和位置，workload 显式 --control-facts；未伪造 SOAR 命中|新增语法必须附真实反例和期望语义|
|C01–03|AdvisorServiceTest 和本地 Chromium verify_ui.py 通过|仅本机授权；无公网服务、组织角色和集中密钥托管|
|C04|WatchTest：本地文件、状态、静默、确认与恢复|未接外部投递系统；不保证消息恰好送达一次|

## 实施前基线（保留原始缺口）

- 现有 Java SDK 和 CLI 支持 AST 作用域及列绑定、诊断、改写、索引建议；workload 读 pt-query-digest 聚合报告并按**累计耗时**排序。82 类审核中 77 类有定位诊断，5 类只有指纹长度策略验证，不能视为都能自动优化。
- 固定 SOAR 清单 188 项，183 项有入口。JOI.003/004 注册回调未启用，innull、or2union、join2sub 原样返回。它们不是五个待补的有效优化。入口覆盖也不等于行为完全一致。
- 已能对受限的分组 YEAR 查询及显式 or2in 的有界投影做实测。DATE 已有改写和测试夹具，缺的是通用入口下的自动选择及对照。已有索引实建测试，不是面向用户的索引试验功能。
- 已知差异：每版 64 个索引场景中，物理建议 38 同、24 异、2 个上游错误；固定版展示 62 同。另 12 个别名连接场景中，物理建议 10 异，未实测这 12 个的收益。不能把仅展示的 DDL 或改变语义的预览提升为自动执行候选。

## P0 原始验收标准：让程序直接给出可信优化结论

|编号|现状与缺口|完成判据|阶段|
|---|---|---|---|
|A01|部分：单候选和显式序列已有，不会比较多种方案|每条样本输出基线、候选来源、前置条件、去重、跳过原因和最终决策；无私有 SQL 泄露|M1|
|A02|部分：单表日期函数、OR 和复合条件缺统一准入|实测 DATE 范围、同列 OR 合并及它们在独立 AND 分支的组合；证据回指原 SQL|M1|
|A03|缺失：多候选公平测量及择优|同一快照、等量轮次、原文对照，能判不一致、无收益、不可比、没有明确胜者|M1|
|A04|部分：单条和批量的验证范围不一致|同一请求经两入口得到相同决策；文本和 JSON 均能独立解释；累计耗时排序不变|M1|
|A05|部分：JOIN 诊断及预览已有，复杂 JOIN 缺自动验证|先验证两表内连接谓词改写，再逐类扩展；含重复、NULL、别名、自连接、外连接保留侧反例|M2|
|A06|部分：子查询有改写和夹具，缺程序自动验证|半连接、重复键和三值逻辑分别验收；不可证明的 NOT IN 不自动改写|M2|
|A07|部分：分组 YEAR 有实测，普通聚合受限|验证分组 DATE、COUNT 非空条件及 HAVING 的可下推子集；检查空集、NULL、标签与类型|M2|
|A08|部分：深分页可诊断，缺可验证候选|先做唯一全序下等价延迟关联；游标翻页另列为需接口变更的建议，不冒充同页等价|M2|
|A09|部分：索引仅建议，实建限测试夹具|独立一次性克隆验证原文/改写 × 有无索引，输出建索引成本、收益和不可用原因；补 12 条别名连接实测|M3|
|A10|部分：缺场景分层的业务收益基线|按模板数与累计耗时分别报告诊断、候选、可验证、通过、有效收益及失败原因；合成数据不混入业务收益|M1–M3|

## P1：独立立项，不阻塞 M1

|编号|缺口|验收边界|
|---|---|---|
|B01|原始 MySQL 慢日志流式导入|多行、时间、轮转截断、坏记录、脱敏、内存上限；与已有 digest 路径分开|
|B02|自主指纹与聚合|固定语料对照，保留真实样本与占位符区别；核对调用次数和累计秒数，不把归一化指纹拿去执行|
|B03|按用户、库、时间窗筛选和平均耗时、P95/P99|仅用有原始观测或可合并分布的数据；不平均分位数，不从总耗时推 P99，缺维度说明原因|
|B04|历史趋势、退化检测、优化收益跟踪|同口径版本、样本量和窗口；拆分调用量增加与单次变慢，支持基线回滚|
|B05|SQL 审核接入 CI/CD|离线策略、基线差异、可配置阻断、退出码、可定位报告；不连接业务库|
|B06|MySQL 8.4 兼容性|固定补丁版本重跑语法、计划、计数、权限和超时矩阵；保留 8.0.20/8.0.44 回归|
|B07|当前版本发布整理|本地验收不等于远端发布。仅项目源码、测试、文档、脱敏证据；复核目标仓库和隐私，另行确认推送，不上传 JAR|
|B08|扩大语法与规则覆盖|跟踪尚无语义证据的 5 类管理/事务命令及新增真实语法反例；上游无有效诊断时不虚构命中|

## P2：按使用规模决定

|编号|缺口|启用条件与最小交付|
|---|---|---|
|C01|REST API|有远程调用方时封装同一 SDK，鉴权、限流、取消和脱敏，不接收任意 JDBC 目标|
|C02|Web 管理界面|有跨团队报告需求后先只读展示排名、证据和前后差异|
|C03|多实例管理|需要跨实例运行时增加凭据引用、实例授权、并发预算和审计|
|C04|定时巡检与告警|有 B04 基线后做去重、静默、确认和停用，默认不自动执行候选|
|C05|自定义规则与插件|已有配置阈值；先做版本化策略和隔离测试，确有外部扩展需求再设计插件接口|

**不作为缺陷处理：** 不执行任意替代 SQL、不从指纹还原参数、不自动在业务库建删索引、不把一次结果一致表述为普遍等价、不强行将安全策略改成上游有风险的行为。
