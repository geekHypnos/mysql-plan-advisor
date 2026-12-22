# MySQL Plan Advisor v0.6.1：业务 SQL 双库只读对照

2026-12-16 · 按第二轮审核意见修订；已实施，发布另行确认。基线 v0.6.0，文档基线 9284ba1。[实施计划](../plans/2026-12-16-readonly-index-compare.md) · [上版实验口径](2026-12-15-workload-index-lab.md)

## 1. 要回答的问题

用户有一条带实值的慢 SQL 和一个准备验证的普通索引。只做改写、只加索引、两者一起做，各自是否减少了实际检查行和服务端时间？结果是否一致？程序直接输出证据和判断，不能要求用户根据两份报告自行相减。

**首版范围**：同一台隔离 MySQL 实例、两个不同 schema、同名表、同一只读账号、一个显式指定的新增索引、一个原文、每次四格至多一个系统签发的改写。用户负责准备静止副本、建键、更新统计和授权。两个 schema 而非两台服务器，可减少机器差异，但无法消除缓存、统计、页布局和并发影响。不同主机、不同账号、任意跨库 SQL 暂不接入。若用户主要是两台独立服务器，须先重新审范围，不能把本版当成已支持。

不扩写法、不接 workload 批量回放、不自动生成或执行建键 DDL、不采集生产日志、不复制库、不引入服务或公共 SDK 类型。保留 v0.6.0 合成写成本工具；禁止业务库写测，写入代价、生产收益始终 UNKNOWN。

**审核取舍**：只验证本次实值查询的结果，不另写全表一致性工具。适合先在测试副本筛选值得进一步验证的索引，不适合证明两库等价、预测上线收益或决定自动部署。没有两个可用副本时直接用已有单库 compare；只想低成本看计划时分别使用 analyze，不增加第三种实验模式。

## 2. 调用契约（拟定，当前版本不可用）

在隔离实例上由操作者准备 app_base.orders 与 app_indexed.orders，后者仅增加一个名为 idx_created_at 的可见普通二级 BTREE。两侧有相同整数主键 id 和 DATETIME 列 created_at。query.sql：

    SELECT id FROM orders WHERE DATE(created_at)='2024-02-29';

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare \
      --auto-optimize --auto-shape rows --isolated-readonly --password-stdin \
      --url jdbc:mysql://localhost:3306/app_base --user reader --sql-file query.sql \
      --index-schema app_indexed --expect-index idx_created_at \
      --format json --save-json private-new.json

- 只有 --index-schema 与 --expect-index 两个新增参数，必须成对出现，且要求 --auto-optimize 和 --isolated-readonly。分别指定 K1 的库名与新增键名；缺项不回退单库。默认且仅有结果级核对，不引入 --allow-data-check 或 --data-check。支持 MySQL 8.0.20、8.0.44、8.4.4。
- 沿用单条 compare 的 URL、账号、一行密码和 SQL 文件。仅解析一次密码，派生地址只换 schema，禁 URL 参数、凭证、列表、路由、转义及路径注入。新增名称只接受 ASCII 简单标识符，长度 1–64；库名忽略大小写相同即拒绝。索引名只用于元数据值比较，不拼 SQL。不得从报告或 SQL 注释取连接信息。不得传入 Q1、第二条 SQL 或报告中的 DDL。
- 支持默认 rows 与显式 --auto-shape group2。rows 沿用 CheckedRowQuery.parseAutomatic（单表、无表别名、显式列）；group2 沿用 AutomaticShape、GroupPush 及现有分组键、聚合、别名、HAVING 与类型证明，不能先套 rows 规则。两者均先于连接拒绝库限定表、JOIN、子查询、锁、未绑定参数、多语句及形态外语法。不能把分组 COUNT(*) 与 rows 的 SELECT * 混为一谈。group、page、page2 后续逐项验证再开放；多表另立范围。
- 不带新参数时保留原路径、请求数、输出、超时和退出码；不影响 analyze/verify/workload。首版不是通用任意 SQL 验证器。

group2 验收示例（改用 --auto-shape group2，预期新增键为 tenant_id 上的 idx_tenant_id）：

    SELECT o.tenant_id,o.state,COUNT(*) AS n,SUM(o.amount) AS total
    FROM g_scale o GROUP BY o.tenant_id,o.state HAVING o.tenant_id=99999;

用 v0.6.0 案例 214 相同形态；只有现有引擎证明可下推才执行生成的改写。

## 3. 先判可比性，再测性能

### 3.1 顺序与资源

1. 本地校验参数、URL、输出路径、单条 SQL、AST 与现有安全门槛，失败零 JDBC。复用同一个受控输入读取器，不两次调用会消耗 stdin 的 Online.open()。
2. 每轮独立打开两个新物理连接，复用 WorkloadOnline.target，分别核对 DATABASE、CURRENT_USER、直接授权、当前角色、服务端 UUID、版本、连接 ID。要求不同连接、同实例、同账号、不同且精确匹配的库；禁止活跃角色、写权限、授权转授、不能解释的授权。仅允许原有只读权限集合。禁止复用借用连接、重连或降级目标。先把两侧都核验完，再接触样本表。
3. 两侧均用 REPEATABLE READ、只读一致性快照；先固定两侧基表的表定义（在事务内持有对该表的元数据锁），再做结构和会话核对。只允许持久 InnoDB 基表；视图、临时表、权限不足、元数据不全一律拒绝。核对连接身份、事务只读、隔离级别、sql_mode、时区、客户端/连接/结果字符集、排序规则、optimizer_switch、统计相关会话设置。设定后读取实际值，差异不强行纠正。测量结束复核身份、会话与结构，任一漂移作废该轮，不发布收益。ROLLBACK 后关闭，不依赖连接池清理。
4. 首轮先测 K0 再 K1，第二轮使用全新连接和快照先测 K1 再 K0。每轮仍先完成两侧核对与独立签发。两次快照不是一个跨库事务；结构基线、ΔK、身份与 Q0 的类型化结果须跨轮稳定；连接 ID 仅在各自生命周期内保持不变。第一轮不可比就停止，不为凑四格继续。无并发测量、无自动重试。

### 3.2 只允许一个已知结构差异

- 复用已有表定义读取和索引解析。比较 SHOW CREATE TABLE 的完整结构：表名、引擎、列序、类型/长度/精度、字符集和排序规则、NULL、默认值、主键、已有索引及表选项。仅忽略表级自增下一值及已证明的语法格式差异，不能用全局正则删除索引行或忽略定义顺序。对不支持的分区、外键、生成列、隐藏列、函数键、不可见键、无法无损解析的子句保守拒绝。表定义必须同名同义。
- 按有序键部件比较 information_schema.statistics（名称、唯一性、类型、可见性、列、方向、前缀、表达式），不比较易变基数。与 SHOW CREATE 交叉核验，忽略估算值而不忽略已有索引改名、删除或列序变化。移除 K1 中唯一匹配预期名称的新增定义后必须与 K0 完全一致。新增键限定非唯一、可见、完整普通列、全 ASC BTREE。没有差异、多键、替换键或同名不同定义均停止。已有可见等价左前缀覆盖，报告 EXISTING_PREFIX_COVERS，不把冗余键当新收益。验证的是用户已安装的键，不冒充程序推荐。
- 统计信息、数据页与机器负载不可证明相同，报告限制；只使用“在本次副本观察到”，不能断言唯一因果。

### 3.3 结果级核对，不为证明一致而扫描整表

- 结构核对仍覆盖整表元数据，数据值只比较获准 SQL 的输出。取消由全表摘要引入的单整数主键、10 万行、32 列、行宽、全表 64 MiB 和列类型白名单。无关列为 JSON/TEXT、复合主键或无主键本身不阻断；若结构解析不完整、所选列不安全或原形态有更严格约束，仍拒绝并说明真正原因。
- 禁止新增全列读取、全表计数、抽样、校验和或按主键排序。保留原有的元数据、零行绑定、日期有效性等安全证明；validDates 及业务查询仍可能扫描大表，不能承诺零扫描。证明仅访问必要列，纳入总预算，单列耗时。用各格实际执行结果做比较，不专门再执行一次 Q0。
- 首轮 A 预热结果为基准。先确认 C 的 Q0 与 A 一致，再测对应的 D；反序轮仍与首轮基准比较。A/C 不同或同一原文跨轮变化为 SOURCE_RESULT_MISMATCH；改写与同侧原文不同为 RESULT_MISMATCH。两者均立即停测，撤销整例收益。相同结果可能来自完全不同的底层分布（例如匹配行相同、未命中行数不同）。始终输出 dataCheck=RESULT_ONLY、datasetEquality=UNVERIFIED；仅完整核对后才写 resultEquality=MATCH。跨库变化标 OBSERVATION_ONLY，不写“由索引导致”。严格全表核对留待 v0.6.2 评估，不预留参数或实现。

## 4. 四格实验与判定

|格|快照|执行内容|
|---|---|---|
|A|K0|原文 Q0|
|B|K0|程序签发 Q1|
|C|K1|相同 Q0|
|D|K1|同一目标重新签发的 Q1|

### 4.1 候选选择与预算

- 每侧在本侧快照独立 prepareAutomatic、confirm、inspectAutomatic、explainGenerated；按形态执行日期或分组证明，复用同次 AST 匹配。Q0 非法、授权失败或安全校验异常必须停止，不能降级。两边仅有一个相同候选时直接冻结 Q1；按形态、规则、块号、编辑位置和完整 SQL 核对，不只比候选编号。
- K0/K1 先独立签发，按完整目标求交。若只有一个共同候选，直接验证；多个时仅用已有 AST 绑定的索引建议（改写列匹配新增键首列）和 K1 普通 EXPLAIN 双重证据筛选，唯一明确相关者进入四格；多个均选键不按估算强选。不能按 K0 耗时淘汰候选。无候选、无共同目标、无法区分分别标 NO_SAFE_REWRITE、CANDIDATE_NOT_SHARED、MULTIPLE_CANDIDATES，仅运行安全的 A/C。反序重新证明目标，漂移终止。计划前后核对，漂移标 PLAN_CHANGED，不把估算当运行轨迹。
- 筛选不执行样本。两轮四格最多 72 次，A/C 最多 36 次，其他请求另计。双库独立顺序执行，复用底层 run 与类型化比较，不改变 AutomaticTrials 的单库淘汰语义。任何错结果立即终止，后续样本次数为零。
- 先检查次数上限和剩余时间，CLI 帮助说明最大成本，执行前在 stderr 发脱敏预算提示。首轮从已有预热取得各格墙钟样本，按每格剩余次数乘其已观测平均墙钟求和（含反序；未观测格标未知，不能视为零）。只对实测阶段估算；每轮结束复核。已知部分就超剩余预算（含 5 秒清理预留）时停止，标 BUDGET_INSUFFICIENT；无可靠估计仍受硬限。例：四格平均 2 秒需约 144 秒，不得缩轮取胜。估算不是保证，不额外跑探针或用 EXPLAIN cost 换秒。

### 4.2 计量与结论依赖

- 每侧普通 EXPLAIN JSON 保留节点路径、访问方式、估算行数、实际选择键的角色。仅该库、该表、该查询块且真实选中新增物理定义算 selectedNewKey；possible_keys 不算。每侧预热一轮、正式八轮，双格轮换执行先后，单格独立测满。沿用 GroupedYearComparison.run 事件身份和 typed bag，核对类型、列标签、精度、NULL、重复次数，所有轮次与首个 A 一致。每次最多 10000 行、2 MiB。结果不等立即停止，按 §3.3 区分原文和改写不等；空集只报观察。
- 每格保留 8 个 ROWS_EXAMINED、TIMER_WAIT 转换的服务端 ms 及缺失码，缺值不填零、不补轮、不用客户端计时替代。缺失格计数阻断所有依赖该格的边，单边冲突只影响该边；缺必需证据不作依赖该边的判断。计数权限不足说明需要的 performance_schema 表和 consumer，程序不自行开启。
- 把测试侧 IndexMatrix 的纯判定移入产品 CLI 包，保留 v0.6.0 历史夹具契约。AB、CD 用 OptimizationDecision（同快照至少 6/8 胜、耗时中位数至少降 1 ms 且 10%、检查行不增）。AC、BD 不计配对胜次，两轮均达到同样时间、行数门槛且使用新增键才报 OBSERVED_READ_GAIN；即使未选键，双轮耗时均增加至少 1 ms 且 10% 仍报 READ_REGRESSION。AD 只衡量联合变化，不替代 AC/BD。
- 先处理整例阻断，再逐边计算。每条边分别给出选键、检查行变化、耗时变化、配对胜次（仅 AB/CD）、状态和原因。计划选键不是实际提速，检查行下降不是耗时达标。完整性与结论分开：evidenceCompleteness=COMPLETE/PARTIAL 按本布局所需边计算，uncertainEdges 列出缺测、未知或反序冲突，未计划的 B/D 不算缺测。

|要回答的问题|所需证据（均需正反序达标）|
|---|---|
|原索引下改写是否改善|AB|
|原文加键是否改善|AC|
|改写后加键是否改善|BD|
|已加键时改写是否改善|CD|
|联合方案是否分别优于另外三格|AD、BD、CD；不依赖 AC 或 AB|
|完整比较及排除其他选项|所有相关边都有可靠结论|

- 双库单独汇总：先判 COMBINED_GAIN（AD、BD、CD 全达标），即使 AC 不确定也保留 PARTIAL。否则若四格仍有未决边，保留已知逐边结果，总结 INCONCLUSIVE；仅完整证据才沿用旧版单项、并列、回退和无收益判定。A/C 布局只报 AC，scope=INDEX_ON_ORIGINAL，不生成 INDEX_ONLY 排他结论。不可改动旧合成实验的汇总规则。
- 示例：正序 A/B/C/D=100/30/88/2 ms，反序 100/31/99/2 ms，结果非空一致、检查行不增、配对及选键达标时，AC 减少 12% 和 1%，判 ORDER_CONFLICT；AD、BD、CD 均稳定，输出 COMBINED_GAIN、PARTIAL、uncertainEdges=["AC"]。这是本次观测，不是生产建议。若 BD 缺计数，则不能报联合收益。
- 结构/身份/安全失败、结果不等、签发漂移、预算中止、未完成两轮均优先于局部收益规则；只保留合法观测，不给成功结论。零行、缺计数、未选键、无收益须分开说明。

## 5. 失败、输出和兼容

- 从首个连接开始共用 120 秒单调时钟硬限，覆盖连接、预检、筛选、签发、读取及取证；每条语句上限 min(5 秒, 剩余时间)。扩展 WorkloadDeadline 的受控资源跟踪或等价复用，不用两个各 120 秒的嵌套任务。超时后禁止新请求，在独立路径废弃两连接，不能等待 cancel 完成；迟到连接同样关闭，后台不能改写已输出报告。清理失败单独标注。
- 文本/JSON 共用一个脱敏结果，顶层 dualCompare 含 scope、comparability、checks、rewriteStatus、rounds、edges、readVerdict、reasonCodes、writeCost、limitations；不复用旧 winner。文本及 JSON 均明确结果一致不证明数据分布一致，只报告副本观测。默认只显示 A–D、角色、规则码、位置、数字、固定原因和下一步；禁止 SQL、字面值、库表键名、URL、账号、服务器 UUID、数据摘要及异常原文。私有 --save-json 可含原文、完整改写、索引定义与诊断，不含密码、结果行或连接信息；只创建新文件，拒绝覆盖、符号链接和不安全权限。未保存时明确怎样获取改写。
- timing 使用单调墙钟，分列 connectionMs、metadataMs、planningMs、selectionMs、measurementMs、cleanupMs 和 totalMs，分别覆盖两轮全部已发生工作；日期证明计入 planningMs。dataCheckMs 为结果比较的子耗时（包含于筛选/测量，不能重复相加）。未执行阶段为 null。服务端每格 ms 不含客户端核对；同时给出计划/实际样本数、计数来源及上限。示例行动：“两轮 D 均优于 B/C，建议在代表性数据上复核写入成本”，不能输出部署授权。
- 退出 2：参数组合错误；1：非法 SQL、目标拒绝、结构不可比、原文漂移、预算中止、超时、执行错误、结果不等或写报告失败；0：完成可比的观测，允许无收益、A/C 或计量不足，须检查 readVerdict。不可比只显示已取得的安全证据，不执行额外探测。原因至少区分 TARGET_IDENTITY_MISMATCH、TARGET_NOT_READ_ONLY、SESSION_MISMATCH、SCHEMA_MISMATCH、INDEX_DELTA_MISMATCH、SOURCE_RESULT_MISMATCH、CANDIDATE_DRIFT、BUDGET_INSUFFICIENT、RESULT_MISMATCH、INCOMPLETE_COUNTERS、TIMEOUT。无数据库变更，回退只需移除三个开关。
