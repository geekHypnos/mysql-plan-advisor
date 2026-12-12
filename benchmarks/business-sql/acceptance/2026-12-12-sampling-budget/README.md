# I11 / P17：采样阈值、行数保护和固定版回退

固定 SOAR `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`。受测 JAR SHA-256 为 `e26c206ca542cc9b8590e51faf67ace8dd93dcb4df086c5a6a2e2f047e1c5d8a`。本构建通过 1,880 项 Java 单测、双版本 IndexBudgetIT 及 UniqueSamplingParityIT。前一构建的全量回归不计入本次。

- 8.0.20：[Java 与应用连接日志计数](8.0.20-index-budget.json) · [固定二进制与唯一键对照](8.0.20-unique-sampling.json)
- 8.0.44：[Java 与应用连接日志计数](8.0.44-index-budget.json) · [固定二进制与唯一键对照](8.0.44-unique-sampling.json)

两端分别建立一次性表，列 a 依次为 1、1、2、NULL、3。核对 `SELECT id FROM over_budget WHERE a=1`。固定二进制把合成数据采到独立测试库；Java 只读隔离快照，在启用行数保护后先探测上限外的第一行。每版结果相同：

|配置行数上限|最低散粒度|固定版输出|Java 显式兼容排名|Java 行数探测 / 聚合次数|
|---:|---:|---|---|---|
|4|50%|建议 a，显示 50%|建议 a，假设 50%|1 / 0|
|4|51%|无建议|无建议，假设 50%|1 / 0|
|5|50%|建议 a，显示 60%|建议 a，实测 3/5|1 / 1|
|5|51%|建议 a，显示 60%|建议 a，实测 3/5|1 / 1|

Java 的 `serverFiveRowGuards` 和 `serverFiveRowAggregates` 来自服务端通用日志，并非报告反推。未开启兼容假设时，超限保留未采样候选，不给分数；配置上限 8、命令行上限 4 的对照仍按 4 执行。另一个四行表的 a、b 分别为 50%、100%，49/50/51 三个阈值下分别建议 (b,a)、(b,a)、(b)。上游按表状态估算行数，本工具按快照检查边界；不宣称任意生产数据下两者必然相同。

从 `benchmarks/business-sql/parity` 运行：

~~~sh
python3 check_sampling_budget.py ../acceptance/2026-12-12-sampling-budget ../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
~~~
