# Percona QAN 七天公开 MySQL 查询样本：2013-07-01 至 07-08 UTC（左闭右开）

**固定来源：** [003 报告夹具](https://github.com/percona/qan-api/tree/44dc676879a470120e39e39593083854e4248987/test/qan/003)、[对应旧版归档](https://github.com/percona/qan-api/tree/44dc676879a470120e39e39593083854e4248987/test/qan/july1-7)、[上游读取 003 的 UTC 测试](https://github.com/percona/qan-api/blob/44dc676879a470120e39e39593083854e4248987/app/models/reporter_test.go)、[数据库字段定义](https://github.com/percona/qan-api/blob/44dc676879a470120e39e39593083854e4248987/schema/pmm.sql)。这是公开的历史 QAN 测试归档，**不是本项目的生产流量**；原 MySQL 小版本和原客户端绑定协议未公布。

## 分母与权重

- 实例 3 有完整 2016 个不重不漏的五分钟全局桶（每天 288 个）。共 20160 条已发布的查询类时间桶；两份归档在实例、类、起止、次数和总耗时上逐行集合一致，只算一次。上游的 query_count 是调用数，Query_time_sum 是秒，十进制乘 1000 得毫秒。按类指标求和，不用全局行的次数摊派给类。
- 全局记录 285225591 次，已发布的 119 个类合计 230439235 次，两者不相等；绝不把类指标充当完整实例负载。为避免把缺 schema 的类硬配到数据库，只研究**源归档中 SHOW CREATE TABLE 与 SHOW TABLE STATUS 同时唯一指向 S01** 的 29 个类。S01 是类关联的 schema，不证明每次调用的会话默认库。29 个 checksum 和指纹均各自唯一。其他 schema 及归属不清的类不在预定范围。
- 预设 Top N=20，在整个七天内累计后排序（不是逐日取 Top）；并列按稳定 ID 排序。入选 20 个模板，226331714 次调用，21650869.049 ms。[模板形态、次数、总毫秒](template-shapes.csv)；[逐日核对与样例引用](provenance.json)。其中 ? 和 ?+ 属于 QAN 归一化语法，**不是**应用绑定参数。展示用标识符经过一致匿名化，不应回送执行。
- 第二条独立核对路径：把旧版归档耗时转成整数微秒，在 SQLite 按类 GROUP BY、SUM 后排序，核对全部 29 类调用数/耗时及 Top 20，与 Decimal 聚合一致。

## 正式 T1 vs. 日志代表语句

[T1 正式结果](t1.json)：分母和权重已取得。原输入只有 QAN 指纹及服务端样例；后者不是采集端对应用原文/参数化的证明。也没有这批 SQL 的 EXPLAIN 或足以验证候选的真实库表。因此四项都是“已证实是 0/20，否 0/20，未评估 20/20（100% 权重）”，含义是**无法判定原模板的实际覆盖，不是实际覆盖率 0%**。

另按同样的分母、相同权重独立计算[代表语句实测](example-coverage.json)。每个入选类取七天内时间最早的可用上游 query_examples 原文；绝不把 ? 填常量。只记录 SHA-256、时间和引用，不入库其 SQL 或参数。以受测 JAR fe5541f02e804a48c47320d742b37dba9668e2ff7da2f1ec2b8d5cedb70e3d02 运行 reviewSql、analyzeOwned 校验哨兵；未连接数据库。REJECTED 不是 NO_FINDING。示例上的判定不能证明每次执行均相同。

| 代表 SQL 能力 | 是（模板数 / 耗时占比） | 否 | 未评估 |
|---|---:|---:|---:|
|通过在线入口校验|12/20，99.63%|8/20，0.37%|0|
|静态 SQL 规则命中|13/20，42.72%|5/20，57.22%|2/20，0.06%|
|计划规则命中|0|0|20/20，100%|
|完整在线改写|0|8/20，0.37%（校验拒绝）|12/20，99.63%|

## 复算
在本目录执行；上游包与原文只放私有临时目录。extract.py 核对两个版本的指标、桶连续性和类键；指纹和原始输入绝不混算。
```sh
set -eu
umask 077
d=$(mktemp -d)
curl -fsSL 'https://api.github.com/repos/percona/qan-api/tarball/44dc676879a470120e39e39593083854e4248987' -o "$d/upstream.tgz"
python3 extract.py "$d/upstream.tgz" "$d/batch" "$d/examples"
jar=../../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
java -cp "$jar" ../oss-samples/Review.java "$d/examples" > "$d/batch/example-review.csv"
java -cp "$jar" ../oss-samples/GuardReview.java "$d/examples" > "$d/batch/example-guard.csv"
python3 gap_review.py "$d/batch"
python3 ../../baseline_report.py --batch "$d/batch/batch.json" > "$d/batch/t1.json"
python3 score_examples.py "$d/batch" > "$d/batch/example-coverage.json"
for f in soar-gap-review.csv batch.json top-templates.csv template-shapes.csv provenance.json t1.json example-review.csv example-guard.csv example-coverage.json; do cmp "$f" "$d/batch/$f"; done
```

[高耗时模板 × SOAR 对照](soar-gap-review.csv)按模板累计毫秒排序；仅指出代表 SQL 的规则，原模板缺口保持待评估，多条规则不重复计算模板耗时。
