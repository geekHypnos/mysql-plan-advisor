# T1 公开数据筛选（2026-12-02）
本次不启动数据库。外部案例独立于 private-batches；即便获得完整数据，也只能报告该公开样本的覆盖。

| 来源 | 可用证据 | 用途与限制 |
|---|---|---|
| [Percona Toolkit 官方慢日志夹具](https://github.com/percona/percona-toolkit/tree/3.x/t/lib/samples/slowlogs)，抽查 [slow024.txt 固定 blob](https://api.github.com/repos/percona/percona-toolkit/git/blobs/3329fe72c4699fe3d5fe72112c4e3a1c08b083e3) | 解码后核对 Git blob SHA-1；按行首 `# Query_time:` 得 4 条，合计 8000 毫秒；`# Time:` 日期标记仅 071015 | 可作 MySQL 格式夹具。不能证明生产来源、窗口完整或七天模板权重；此抽查不代表整个目录。 |
| [Percona 实际排障案例](https://www.percona.com/blog/identifying-high-load-mysql-slow-query-log-pt-query-digest/) | 发布了慢查询、耗时及聚合分析的节选 | 案例说明，不是可复算的七天逐模板全集。 |
| [Amazon Science Redset](https://github.com/amazon-science/redset) | Redshift 真实负载的到达时间、执行耗时及特征指纹 | 可单独验证七天排序方法；不是 MySQL，特征指纹不是 SQL 文本指纹，不用于 MySQL 诊断或改写覆盖。 |

结论：上述来源不导入 T1 正式批次，不拼接不同来源的 SQL 和耗时，不把四项能力记为零。未找到可核实的合格批次不等于不存在此类公开数据。

首批离线应用结果见 [Percona 公开案例集](public-cases/percona/README.md)，与 T1 正式批次分开。

### 2026-12-03：连续七天、有模板/次数/总耗时的追加筛选
- [公开 MySQL 慢日志，固定修订](https://gist.github.com/JordanMagnuson/68e3ab30ff9b6ccc5a96/d0ccc3a8698b2d5396212f70cecdbfe96976c719)：已取完整 2,273,186 字节（与发布方声明大小相符，不是 GitHub 截断预览）。1,697 个 Query_time 头，所有显式 Time 日期仅 140718。不具备连续七天的证据，不发布原日志或标识符。
- [Percona PMM 演示](https://docs.percona.com/percona-monitoring-and-management/3/index.html)：网页入口返回 200；按[官方报告定义](https://github.com/percona/pmm/blob/main/api/qan/v1/service.proto)匿名请求 2026-11-23 至 2026-11-30 UTC 的只读报告，接口返回 401 Unauthorized，没有取得行。文档展示报表能力不是取得了一个批次；不使用或猜测账户。
- [QueryBot5000 数据发布说明](https://github.com/linmagit/QueryBot5000/tree/3e74585f35b7da36726441142632c433c67a62f4#inquiry-about-data)和[原论文表 1](https://www.pdl.cmu.edu/PDL-FTP/Database/sigmod18-ma.pdf#page=2)：长达 507 / 85 天的 Admissions / MOOC 是 MySQL，但作者未开放这两份原 trace；公开的 BusTracker 抽样来自 PostgreSQL。
- [Dolt 发布的 MySQL 对照页](https://www.dolthub.com/docs/sql-reference/benchmarks/latency/)给单次两分钟测试的延迟中位数，不提供所需七天逐模板调用数和总耗时。不用中位数乘次数估算累计值。

这些源不进入 T1 分母。后续候选必须同时证实：实际 MySQL、同一来源可截取连续七天、能按 schema 与模板聚合 SQL 调用次数及耗时；只有这些条件满足才运行正式覆盖报告。
