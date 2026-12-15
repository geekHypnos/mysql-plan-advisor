# 自动优化基线 · T0

[baseline.json](baseline.json) 来自已归档的 [Percona QAN 七天公开聚合](../public-cases/qan-week-20130701/README.md)，不是 pt-query-digest 原生产物。freeze.py 仅转成导入结构，不填 example.query。固定版本、摘要、UTC 窗口、模板身份和来源见 JSON 与输入表。29 个已导入模板合计 21656.188422 秒，Top 20 为 226331714 次、21650.869049 秒。没有可信快照、绑定参数或代表 SQL，旧版 20 条均 NO_SAMPLE；不能拿这些指纹测试实测收益。旧版本未统计的新指标为 null 而不是 0。真实应用绑定样本未提供；来源未知按未知处理。

    python3 benchmarks/business-sql/auto-optimize/freeze.py target/mysql-plan-advisor-0.1-SNAPSHOT.jar --auto

[controls.tsv](controls.tsv) 为独立合成样本，不计入上述分母。setup=base 用 [schema.sql](schema.sql) 的只读快照，12,000 行，id 从 1 至 12000；前四行 state 依次为 1、2、1、2，label 为 NULL、NULL、x、x；余行为 state=3、label=y。前四行 created_at 分别为 2024-02-29 00:00:00、当天最后一微秒、次日零点、NULL；余行统一 2023-01-01 零点。会话使用 UTC、utf8mb4、严格模式，保留实际 sql_mode、版本及数据摘要。no_secondary 不建两个次级索引，no_metadata 为纯离线，no_counters 为禁用语句计数权限。expected 是输入控制标签，不是执行结果或原因码；YEAR 通过 group 对应样本验证。

OptimizationCoverage 的分母始终是导入类，按 checksum 一类一次，缺调用数或重复身份由 PtDigestReader 拒绝。和旧版按报告全局分母显示的排名占比不是同一个字段。高耗时未推荐列表限前十，原因计数不截断。未推荐包括未选中，不代表全部是缺陷。

## 使用范围

命令见[项目入口](../../../README.md)。--auto-optimize 默认 rows。与手选改写、语义授权、独立索引审计和会话观测互斥；不改变旧 compare、verify、inspect。离线报告不连接数据库；analyze 允许元数据和普通 EXPLAIN，不运行样本，不会仅凭当前 sql_mode 证明日期完整。只在 compare 模式显式选择扩展形态，一个命令不混开多种形态。旧形态单条输出含 SQL；v0.4 新形态单条需 --save-json，批量需 --include-sql --private-report。私有文件均不得覆盖。不得把来自不可信报告的 example、as_select、指纹直接当作执行授权。

    {
      "url":"jdbc:mysql://localhost:3306/app",
      "user":"reader",
      "sourceSchema":"app",
      "samples":{"AB":{"schema":"app","sha256":"<从独立渠道确认的完整样本 UTF-8 SHA-256，小写 64 位>"}}
    }

checksum 关联模板。哈希包括原始空白和分号；这个配置由副本维护者提供，不能从待测 digest 自签。只允许纯 JDBC URL、当前库内未限定的持久 InnoDB 表、直属只读授权。数据库连接由命令独占，不复用业务连接。实测需 performance_schema.threads、performance_schema.events_statements_history 的 SELECT 权限、启用 current/history 和计时。没有计数可保留计划及结果一致性，不输出性能推荐。单条和整批各有一个 120 秒总时限，服务端 SELECT 上限 5 秒；不因候选数延长。未执行 EXPLAIN ANALYZE。

|形态|当前执行子集|明确不推断的情况|
|---|---|---|
|rows|单表直接列投影，DATE(DATETIME) 等合法日期、同一整数列等值 OR、二者独立 AND 组合|未知字典、TIMESTAMP、越界日期、混合比较域、任意函数、排序或截断|
|group|直接整数分组键和 COUNT(*)；YEAR 或 DATE 过滤；或显式别名的非空整数 COUNT(col)；或分组键等值 HAVING|不改可空列 COUNT、聚合别名条件、表达式分组、外连接补 NULL|
|join|两张不同表、显式别名和限定列、整数键 INNER JOIN、左表 WHERE DATE|自连接、隐式 JOIN、USING/NATURAL、外连接、改动 ON 条件|
|semi|正向 IN、内外表均显式别名、单整数键子查询，先分组去重|NOT IN、相关引用、子查询过滤或 LIMIT、异构域|
|page|非空单列整数唯一全序；LIMIT offset,size，offset 1000–10000000，size 1–10000，延迟回表后恢复顺序|非唯一键、表达式、多键、非确定顺序、无法证明等价的游标翻页|
|join3|三张不同表，两个显式 INNER JOIN，新表与先前可见实例等值，WHERE DATE 在首表|前向引用、断边、逗号连接、第四表|
|self|两个不同别名的同表 INNER JOIN，左别名 WHERE DATE|同别名、右侧日期、外自连接|
|outer|不同表 LEFT/RIGHT JOIN，保留侧 WHERE DATE|补 NULL 侧日期、ON 过滤、混合方向|
|exists|单个正向相关 EXISTS (SELECT 1 FROM 单表 WHERE 内键=外键)，只在内侧分组去重|别名遮蔽、额外过滤、嵌套、非等值、NOT EXISTS|

后四类只接受 1–8 个限定的直接列投影、显式别名、同类型同符号整数键，不跨库，不接受 USING、NATURAL、排序、分页或未绑定参数。日期需有效 DATETIME。单条私有文件中的 sql 是原文，_private.candidateSql 保存候选；公开输出不含两者。批量按原排名保留未准入项，optimizationCoverage.stages 区分 diagnosed（诊断完成）和 located（有位置证据）。verification.detailCode 对别名、列、日期归属、关联条件和整数域等给出细分原因；不以拒绝条目减少分母。

扩展样本见 [extended.tsv](extended.tsv)。[实现记录](IMPLEMENTATION.md)解释每项约束。候选生成后还要重新通过校验与普通计划读取。每侧每轮最多 10,000 行、8 列、每格 256 字节、总 2 MiB，超限拒绝，不裁掉末尾再比较。比较标签、JDBC 类型、原始值、NULL 与重复次数；分页额外比较顺序。日期完整性探测可能扫描全表，不含在样本计时内。耗时是本次语句的服务器时间，不是端到端响应时间。

## 如何读结果

1. 先看 findings 的 SQL 区间或执行计划路径。索引建议不执行。originalPlan 与 optimization.baseline.accessPlan 是估算，不能当实测值。候选 edits 用原文 UTF-16 左闭右开区间，结构重建可能覆盖整条语句。
2. 1 轮预热也验结果，8 轮正式轮换正反顺序，临时淘汰不移位。order 中 0 是原文，其余按候选数组从 1 编号。rounds 不含预热。原文和三候选共至多 36 次，不含元数据、日期探测、计划和取计数。快照内每轮都和同一基准多重集比较，基线一旦变化整组中止。错误、超时或中断时只保留已完成证据。
3. 检查 optimization.decision.scores，变化量为候选减原文。只有结果一致、八对计数齐全、耗时中位数至少下降 10% 且至少 1 ms、至少 6 对更快、检查行数中位数不增才合格。前两名相差不足第二名 5% 不强选。没有证明不能用零代替。推荐仅针对本次输入和快照，并非通用等价证明。
4. optimizationCoverage 含全部已导入模板，而 coverage 只看入选模板。合成样本各形态单独统计，不混入公开业务窗口。对照 [after.json](after.json) 和 [baseline.json](baseline.json) 的输入、排名、原因。公开 29 条指纹没有代表参数，不计算节省量。

## 独立索引实验

    python3 benchmarks/business-sql/auto-optimize/index_lab.py

只接受零参数，要求已配置并启动外盘 mysqlqa（COLIMA_HOME、MYSQLQA_STORAGE_HOME、DOCKER_HOST；沿用 dual_workload.external_engine 检查）。Java 21+、离线 Maven 依赖、MySQL 8.0.20、8.0.44、8.4.4 三版本地镜像、Testcontainers 需就绪。它会本地重新打包并运行独立 Java 实验，不是业务库 DDL 接口。两版历史报告在 target/auto-optimize/版本/index-experiment.json。只对 Testcontainers 创建的新实例做初始化；管理员建表、建索引，reader 只读；测试结束关闭实例。不接受现有库、卷、候选 DDL 或 SQL。无可用专用环境时停止，不切换默认 Docker。

实验 0 用 50,000 行确定性日期数据，改写为与生产生成器同形的固定对照 SQL；每种索引条件从同一只读种子重建，逐行哈希校验；原文和改写在各自条件下共享一次快照。201–212 复用已有 12 个别名连接，物理键规格固定，原文分别在原索引和加索引后对照，不冒充自动改写。tickets、covered 各 1,000 行，peers 取相同种子的前 100 行，保证末例三表连接不超过比较预算。213 验证现有 (a,b) 覆盖，不增建。每组 1 轮预热加 8 轮实测；DDL 墙钟时间、次级索引分配空间、自然计划选键与实际耗时分别报告。未测写入成本，不能把索引被选用解释为提速。


### v0.6 三版读侧对照

同一命令为三版生成一份 `target/index-v06/manifest.json`，引用各版的 `target/index-v06/<版本>/<runId>/report.json`。原始文件留在本机。独立收集器通过校验后同时输出 `target/index-v06-summary.json` 和同名 Markdown。必须在 Git 检出目录运行，使用同一构建的 JAR、脚本和源文件。仅限 [固定合成样本](index-v06.tsv)。0 的日期范围和 214 的 HAVING 下推由程序分别在每个快照重新签发，不读取历史实验的手写改写。214 使用 10 万行倾斜数据，所有 active=1，去掉恒真的 active 条件，限制建议为一列以隔离 tenant_id 的作用。201–212 只有原文，213 已有覆盖。键组与建键次数见 groups，cases 用 group 引用，不要按模板重复加总。

A/B 是原索引下的原文/改写，C/D 是加键后的原文/改写。每个版本按 K0→K1、K1→K0 各跑一次，K0Order、K1Order 的 0/1 是原文/改写，第一轮只预热。耗时为语句级 TIMER_WAIT 换算毫秒，检查行数是 ROWS_EXAMINED，不是计划估计。AB、CD 复用同一快照的配对判定，AC、BD、AD 只比较独立中位数。文本中 XY 为 Y 减 X；AD 不能单独证明索引收益。选键按物理定义和查询别名核对，多键只评价组合。空结果、计数缺失、反序冲突不判收益。签发或建议不符合固定预期会停止实验，不回退为手写 SQL。未覆盖的写成本不能视为零。

每个键组的 orders 按实际顺序保存每条 CREATE INDEX 的墙钟毫秒数（不含装载、ANALYZE 和查询）及统计刷新后的二级索引分配字节。space 始终按 K1−K0 计算，反序时符号不变。来源是 information_schema.tables.INDEX_LENGTH，stats_expiry 设为 0。组合空间不拆到单键；缺权限为 UNKNOWN，已有覆盖为 NO_NEW_KEY。分配粒度会产生零差或负差，不能据此认定没有成本。storage 记录页大小、刷盘和 binlog 配置；临时数据目录在 guest tmpfs 上，不能推算生产磁盘或写延迟。

### 写入成本与证据核对

0 和 214 分别测试插入、按主键更新索引列。214 另测相同主键序列更新普通列，若该对照也回退则标记 ATTRIBUTION_UNCERTAIN。各轨迹按 K0→K1 和 K1→K0 反序，每侧重建后预热 100 次，正式 1000 次，每条 DML 单独提交。整段墙钟换算单连接 TPS；从执行到 commit 返回记录单条时延。两次均出现同类退化（TPS 损失至少 10%，或 P95 增加至少 20% 且至少 1 ms）才确认 WRITE_REGRESSION。P99 只展示。未测轨迹不等于零成本，不合并成部署评分。

    python3 benchmarks/business-sql/auto-optimize/collect_index_v06.py --runs target/index-v06 --output target/index-v06-summary.json
    python3 benchmarks/business-sql/test_index_v06.py

第二条命令对内存副本做错误注入，不修改原始报告。收集器核对三版清单、来源与 JAR，重算键归属、读侧边际、后置数据摘要、百分位、写入回退和空间差值。清单用于发现误拼接，不是防篡改签名。失败时整次重跑，不拷贝其他轮次的计数。业务环境只使用 workload 的只读汇总，不能向实验传业务 SQL 或凭证。
