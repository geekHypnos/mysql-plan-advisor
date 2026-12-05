# 公开案例：按年份统计航线，MySQL 8.0.44 真库复现

输入是仓库已有的 [grouped-year.sql](../grouped-year.sql)，取自 [Percona Practical MySQL Performance Optimization 第 29–30 页](https://learn.percona.com/hubfs/eBooks/Percona_PMPO_eBook_3_1stEd.pdf#page=33) 的查询形态，标识符和年份做了替换。不是拿书中 BETWEEN 的计划冒充本次计划。数据为 fixture.sql 生成的 300,004 行，不是原站数据。包含 DATE 空值、年度边界和空分组键。前后使用同一张表同一个已有日期索引，未增加索引。

在一次性库中用管理员运行 fixture.sql，另外配置仅有 main_year 数据 SELECT 和 performance_schema.events_statements_history SELECT 权限的账号，然后在项目目录运行（将端口替换为该隔离实例的端口，密码从标准输入读取）：

    java -jar target/mysql-plan-advisor-0.1-SNAPSHOT.jar compare --isolated-readonly \
      --url jdbc:mysql://127.0.0.1:3306/main_year --user reader --password-stdin \
      --sql-file benchmarks/business-sql/public-cases/percona/grouped-year.sql --save-json evidence.json

程序从 analyze 的 YEAR_EQ_TO_RANGE 候选取 SQL，不读取 grouped-range.sql。对原/新 SQL 分别抓真实 JSON 计划；同一 InnoDB 只读一致性快照内各预热一次，随后交替先后次序执行 8 对；逐次比较完整结果多重集，不依赖 GROUP BY 输出顺序。中位耗时取自 MySQL 语句事件 TIMER_WAIT，不含客户端输出耗时；实际行数是 ROWS_EXAMINED（语句级，不是 EXPLAIN 的估计或物理页读次数）。事件须与本连接刚执行的 SQL 完全匹配；无法确认、分组超过 10,000 或查询超时则失败，不补造数据。结果一致仅指该快照。返回文本和 JSON 都由程序生成，见 [文本](report.txt) 和 [同次完整证据](evidence.json)。

以上证据属于当时的独立 compare 命令，并非本次 workload 的双版本验收。当前 workload 要取得可归属的实测计数，专用账号还需对 performance_schema.threads 有 SELECT 权限；若无法定位线程或事件，程序保留已完成的结果比较和计划，将缺失指标留空并说明原因，不据此宣称性能改善。
