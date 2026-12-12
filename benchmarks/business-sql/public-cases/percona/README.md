# Percona 公开案例：仅离线 SQL 诊断（2026-12-02）
来源一：[Practical MySQL Performance Optimization](https://learn.percona.com/hubfs/eBooks/Percona_PMPO_eBook_3_1stEd.pdf)，航班日期按年筛选和分组计数。grouped-year 和 grouped-range 改了标识符及年份，保留查询形态；year 和 range-control 是剥离聚合后的自建对照，不代表原查询成功。
来源二：[Percona 生产排障案例](https://www.percona.com/blog/identifying-high-load-mysql-slow-query-log-pt-query-digest/)，monitor 对应文中读 performance_schema 的语句。问题涉及监控负载与调用频率，不从单条 SQL 猜测修复方式。

| 输入 | inspect 退出码 | 观察 |
|---|---:|---|
| grouped-year / grouped-range | 1 / 1 | 均被拒绝。SDK 追踪 grouped-year 为 SelectGuard 投影表达式超出支持子集，不是没发现问题。 |
| year | 0 | NON_SARGABLE_PREDICATE 定位到 YEAR(trip_day)=2021；因列类型未知未生成候选。 |
| range-control | 0 | 无诊断、无候选；范围条件未被同一规则误报。 |
| monitor | 0 | 无诊断、无候选；单条文本没有调用频率或并发证据。 |

复算：在此目录执行 `JAVA=/path/to/java sh replay.sh /tmp/percona-replay`，对照 observed/ 的退出码和标准输出/错误。CLI 要求计划文件，placeholder-plan.json 是自建占位，不是来源计划，不评价计划规则、性能或业务覆盖率。两篇来源、五次调用，不按五个生产模板计数。未连接 MySQL。

## 修复后：离线投影 COUNT(*)（2026-12-02）
上表和 observed/ 保留为修复前基线。新包 SHA-256 为 `2dabe214c2c03b63d20ea040fbac1c2d45368b37049965d058d2cd0326857f48`。同一组输入的[新输出](observed-after/)五次均退出 0。grouped-year 的谓词证据 [45,64) 精确指向 YEAR(trip_day)=2021，缺元数据未给改写；grouped-range 无误报。其余三个对照保持原结论。定向测试将不带 COUNT 的分组与不带分组的 COUNT 分开，确认阻因是聚合投影，而非分组本身。此次仅扩展 inspect 顶层投影；不新增在线执行或自动改写能力。离线 Maven package 共 1516 条 Java 测试通过，失败、错误、跳过均为 0。

## 出版物原计划的独立回放
[同一 Percona 电子书印刷页 29–30](https://learn.percona.com/hubfs/eBooks/Percona_PMPO_eBook_3_1stEd.pdf#page=33) 同时刊有原查询和另一条范围查询的传统 EXPLAIN。在 source-plans/ 下只转录可核对的五列，不合成 MySQL JSON，不与改名改年的 SQL 配对。复算示例（在本目录执行）：
`java -cp ../../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar source-plans/ReadPlan.java source-plans/year.tsv`，另一份输入为 between.tsv。

YEAR 原计划为 ALL、未选索引、估算 151253427 行/扫描；BETWEEN 计划为 range、使用 FlightDate 索引、估算 10434762 行/扫描。两个 SDK 报告的估算行数均定位到 rows[0]。特别注意：书中建议的 SQL 是上界排他的半开区间，而随后展示执行计划的 SQL 用 BETWEEN，包含次年零点。由此不能把 BETWEEN 计划认作 grouped-range.sql 的实测计划，不能证明等价性或提速。

## 新包兼容性复核
[逐文件哈希与样本数](soar-replay.json)：新 JAR 对固定 SOAR 输入重新执行，349 个静态、85 个无库索引及 90 个改写回放的 CSV 与前次基线逐字节相同。Python 30 条测试通过。四个历史静态 MISS 仍在；“没有回退”不等于“全部匹配”。

回放退出码：请指定新的或空的输出目录。脚本逐例核对 CLI 退出码并将 JSON 与 observed-after/ 作结构比较；五例全部符合才返回 0，CLI 失败或报告不符返回非零。非空输出目录返回 2，以免覆盖基线。
