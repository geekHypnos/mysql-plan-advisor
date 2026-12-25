# v0.7.0 工作记录：公开负载离线筛查与收益口径验证

2026-12-25 · **仅证据，不是发布验收。** [设计](../../../../docs/superpowers/specs/2026-12-25-business-gain-v070.md) · [实施计划](../../../../docs/superpowers/plans/2026-12-25-business-gain-v070.md) · [逐模板结果](qan.json) · [历史控制](control.json)

后续独立工作：[第二批电商与库存回放](orders.md)。下文的停止决定仅指第一批 QAN。

## T54 · 真实业务与公开归档分开

本地授权交接表 0 条，无真实业务基线。使用 [Percona QAN 原始归档](https://github.com/percona/qan-api/tree/44dc676879a470120e39e39593083854e4248987/test/qan) 的 2013-07-01 至 07-08 UTC 历史测试数据。仅取实例 3 中可关联 S01 的 29 个类，不代表全实例 119 个已发布类，更不是当前用户的生产流量。校验 6 个固定 blob、2016 个五分钟桶、双份归档一致性及既有 Top 20 输入身份。先锁定累计毫秒排名，随后仅对剩余类按总毫秒/调用次数排序；同分按模板 ID。每类使用时间最早的非空原例，未替换参数，未按结果择样。没有可靠选择性分层信息。

|组|模板 N|调用次数|累计毫秒 H|静态命中|已知首个阻断|
|---|---:|---:|---:|---:|---|
|A 累计 Top 20|20|226,331,714|21,650,869.049|15|18 个 SELECT 无匹配快照，2 个 DELETE|
|B 剩余探索|9|15,950|5,319.373|3|7 个 SELECT 无匹配快照，2 个 UPDATE|

两组 E=0，未发 JDBC。G/V/R 均无入选，R/N 和历史触达按计数是 0，但 R/E、G/E、V/G、R/V、检查行变化和节省时间均**不可评估**。静态命中不是性能瓶颈；未实测不是失败。Q1559 与 Q1560 占 A 累计耗时 92.61%，是 IN 和单键等值形态。需要先取得真实访问路径及调用链证据，不能据此删查询、去重、加缓存或承诺节省。

## T55 · 准入裁决

- 29 条代表原文对 YEAR 函数的宽筛为 0；未将指纹当原文。既有 [Percona 航班案例](../../public-cases/percona/README.md) 的单表版剥离了分组，只是合成对照。另 5 条 Percona 慢日志夹具无业务过滤条件，不推断 LIMIT 或删列。
- 额外检查公开线索：[Piwigo 问题记录](https://github.com/Piwigo/AStat/issues/9) 包含 YEAR 与 MONTH 的组合，不能按单个 YEAR 处理；[LinkedIn 教学案例](https://linkedin.github.io/school-of-sre/level101/databases_sql/query_performance/) 使用星号投影，另一条还带连接和分组。都不属于本轮窄入口，未计入 A/B，也不改写后伪装成原文。
- 未发现同时具备原文、可回放数据和可证明收益的缺口。**不进入 T56/T57**：没有增加运行时入口、没有运行 MySQL 预实验或三版 IT、没有启动 Colima、没有本版性能或发布结论。保留原 +15% 门槛。旧版 SOAR 冻结身份核对：175/183 固定验证，8 部分；限定任务 183/183。未重做上游评分。

## T54b · 验收工具和控制组

[汇总函数](../../auto-optimize/business_gain.py) 只读取调用者提供的同来源、同窗口、同版本的 workload 结果。每行是 (匿名模板 ID, 历史毫秒或 None, 实值 ID 到 item 的映射)，没有授权输入用空映射，已冻结实值但缺结果保留对应 ID 和空 item。每一实值只取一个入口；调用者核实输入身份、单位、快照、参数与版本，函数不猜测。E 不以是否获推荐反推。多实值只有同一规则序列都获推荐才计 R。候选失败单列，blocked 为真必须先排查，不能据净增通过。

summarize 输出五项比例、触达、失败分布和当前可计量集合采用前后毫秒。paired 的每个实值对应 (旧 item, 新 item)，按相同实值交集计算两版采用方案的差，不直接相减两个不同集合的百分比。未推荐保留共同原文，旧版无原文实测不补零。新旧推荐 ID 增减仍按冻结全集。不同参数获益不一致时不统一采用。采用方案口径不代表尝试过的候选都没有回退。

C 仅用 v0.6.6 已有 8.0.44 合成 report.json 检验读取，不冒充本次真库数据。核过 meta 的版本及 JAR 身份。A0–A7 按 collect.BASE 对齐，placeholder 无实值，另 7 个有执行输入。N/E/G/V/R=8/7/6/4/0。5 个有基线耗时（含空结果），另 2 个无基线；采用原文故该子集变化 0%。候选计数含 3 个耗时或检查行上升、3 个无收益、1 个空集、1 个结果超限。按候选计不能加到模板数上。无新旧配对运行，不报告版本收益。

## 复算与回归

在独立 v0.6.7（57ea36a03c6c449a426a202b5034d507703c9d87）用 JDK 25.0.5.1、Maven 3.9.9 离线构建。JAR SHA-256 见 qan.json；仅本次构建，不是已上传的发布包。归档采用 GitHub API tarball 的目录结构。运行下列命令时使用该基准 JAR 和本轮脚本，原例只保存在受限临时目录：

~~~sh
B=benchmarks/business-sql
python3 "$B/auto-optimize/review_qan.py" "$QAN_TARBALL" "$BASELINE_JAR" "$OUTPUT_JSON"
python3 -m unittest discover -s "$B"
python3 -m unittest discover -s "$B/parity"
~~~

三批 10/10/9，按 checksum 回填并核对次数和毫秒；两次运行 JSON 一致。原始 SQL、计划、身份映射与二进制均未纳入报告。基准首次 Maven 因回环绑定受限报错 3 项，允许回环后全量 2097 项通过。工作目录历史 release-rows.json 与发布锁不符，原地 Python 校验未通过，未覆盖或解锁；独立发布标签原版 73+97，叠加本轮变更 79+97 通过。

**重开条件**：通过[交接模板](../../intake/README.md)提供授权只读样本、窗口/指纹版本、调用量和总耗时、可执行实值、服务端版本、DDL/索引及对应隔离数据。先挑一个有高耗时证据的模板做同快照对照，不要求必须是 YEAR。若只提供脱敏 SQL 和 DDL，可做结构复现但不能称生产收益。

**English.** Offline evidence only. 29 archived QAN examples were reviewed; none had a matching replay snapshot or a YEAR target. The historical synthetic controls validate reporting, not business impact. No runtime change, live benchmark, or release claim.
