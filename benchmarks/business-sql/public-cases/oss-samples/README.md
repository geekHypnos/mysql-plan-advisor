# 外部公开 SQL 样本（2026-12-03）
本目录不是空白交接模板。percona.csv 是可直接读取的小型带权样本，包含代表语句；job.csv 是复杂 SQL 索引，review.csv 是本次实际逐条调用 MysqlAdvisor.reviewSql(sql) 的结果。未运行 SQL、未造 EXPLAIN；不能用静态命中数推算可改写数、语义等价性或收益。

|来源与选择|样本及权重|本包静态结果|
|---|---|---|
|[Percona Toolkit / slowlogs](https://github.com/percona/percona-toolkit/tree/3.x/t/lib/samples/slowlogs)，固定 009、030、052 三个全为单行简单 SELECT 的夹具，每个夹具内全量取事件|2,382 条日志，按文件及查询形态合为 5 行，共 546,616.217 ms。毫秒来自日志 Query_time，不是本次执行时间。只在这三个文件的简单语法中折叠大小写及数字投影；不是通用 SQL 指纹。文件之间独立，非同一业务窗口|5 个代表 SQL 均有提示，两个 SELECT 星号样本命中 COL.001|
|[Join Order Benchmark 固定版本](https://github.com/gregrahn/join-order-benchmark/tree/a39603662e023e449cb2121997a5034df9e02ebf)，全部编号 SQL；排除建表和建索引脚本|33 组、113 条查询变体。没有调用次数或实测耗时，不借用 Percona 权重|108 条有提示、5 条无提示、0 条异常。7a 的嵌套 OR 已可定位|

来源均标为**公开测试/基准 SQL**，不是原应用参数模板。SQL 命中包括启发式提示，不一定是性能瓶颈；没有执行计划的能力不判定。业务七天基线另计。

## 复算
在本目录运行以下命令；需要 curl、Python 3、JDK 21+ 及本项目已打包的 JAR。下载仅进临时目录，公开 SQL 不自动提交或执行。job.csv 的每行 SHA-256 标识准确的上游输入。
```sh
set -eu
d=$(mktemp -d)
for n in 009:7eece5d8e8207d9f412f7b475457ff200482faa1 030:9bb5dccfad7157b69184398ecbbbfbc26efa7d23 052:37b556a0d69801f951c12f9cd089ff5c98507e66; do
  curl -fsSL "https://api.github.com/repos/percona/percona-toolkit/git/blobs/${n#*:}" -o "$d/${n%:*}.json"
done
curl -fsSL https://api.github.com/repos/gregrahn/join-order-benchmark/tarball/a39603662e023e449cb2121997a5034df9e02ebf -o "$d/job.tar.gz"
python3 build.py "$d" "$d/output" "$d/sql"
cmp percona.csv "$d/output/percona.csv"
cmp job.csv "$d/output/job.csv"
java -cp ../../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar Review.java "$d/sql" > "$d/output/review.csv"
cmp review.csv "$d/output/review.csv"
```
本次受测 JAR SHA-256：fe5541f02e804a48c47320d742b37dba9668e2ff7da2f1ec2b8d5cedb70e3d02。

修复前结果见 [原 118 条回放](review-before-job7a.csv)。本轮仅 job-7a 从 REJECTED 变为 FINDING，另外 117 行未变。[ARG.008 证据](job-7a-evidence.json)在原 SQL 的 UTF-16 区间 [370,441)，包含右侧 AND 分支的成对括号。补测分组在 OR 左侧、右侧、嵌套两层及前置非 BMP 字符时的精确区间。离线 Maven package：1519 条测试通过，无跳过；未重跑真库。

## 同一公开样本：区分离线诊断和在线输入校验
用 [GuardReview.java](GuardReview.java) 将原样夹具文本传给实际 analyzeOwned 入口，在通过校验并索取连接时抛出专用哨兵异常；不连接数据库、不执行 SQL。逐条记录见 [fixture-guard.csv](fixture-guard.csv)。以下统计描述公开 SQL 文本，不推断生产应用提交的原始参数状态。

| 批次（独立分母） | 通过在线校验 | 离线 SQL 有诊断 | 代表计划有诊断 | 在线完整改写 |
|---|---:|---:|---|---|
| Percona 5 个代表语句 | 5/5 | 5/5 | 5 个未评估 | 5 个未评估（未在线运行） |
| JOB 113 条变体 | 0/113 | 108/113 | 113 个未评估 | 0/113（全部在在线入口被拒） |

Percona 中通过校验和离线命中的形态均合计 546,616.217 ms，仅为这些形态的日志权重，不是节省时间。JOB 无逐条耗时，不报告耗时百分比。不能将不同数据集的权重相加。不要用离线 finding 推断线上可执行或可改写。

复用上述临时 SQL 目录：`java -cp ../../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar GuardReview.java "$d/sql" > "$d/output/fixture-guard.csv" && cmp fixture-guard.csv "$d/output/fixture-guard.csv"`。

新包额外冻结回归：SOAR 静态 349 行、无库索引 85 行、改写 90 行与前次 CSV 均逐字节相同；另有 30 条 Python 测试、5 条 Percona CLI 对照通过。非本次 JAR 的实库证据不计入上述结果。

### JOB 全拒绝的原因拆分（只运行输入校验）
以 job.csv 中全部 113 个 SHA-256 校验原文。所有投影均符合 MIN(限定列) AS 别名的列表。仅在语法探针中移除投影聚合、保留整个 FROM/WHERE 原文后，98 条通过，15 条仍拒绝。后者恰为包含 NOT LIKE 合取项的 15 条；在第二组探针中再将那几处改为 LIKE，15 条均通过。另有八条小对照验证：普通列和逗号连接本身可通过；相同投影包 MIN 后拒绝；COUNT(*)、未绑定参数、NOT LIKE 仍拒绝。见 [136 行逐项结果](min-controls.csv)。

**这些 SQL 不等价**，只对输入校验器做单变量实验，不送入数据库，也不作为改写候选。当前真实在线覆盖仍是 0/113，不能记为 98/113 或 113/113。若未来扩展在线支持，优先评估仅限顶层 MIN(普通列) 的投影，另行验证 analyze/explain/verify、结果标签与聚合空集语义，不因语法相近放宽通用函数。NOT LIKE 的索引建议和否定语义需要独立评估，不将其按正向 LIKE 套用规则。JOB 没有耗时权重，这个顺序只表示样本形态影响，不是生产负载排名。

复算：执行前文 build.py 得到临时 SQL 目录后运行 `python3 min_controls.py "$d/sql" "$d/probes"`（目标目录须不存在），再用 GuardReview.java 对 probes 而非 sql 生成 CSV，与 min-controls.csv 比较。

### 带权样本选题结论
[按累计耗时排序的 SOAR 对照](weighted-rule-review.csv)逐条记录命中规则、决策依据及反例。5 个查询形态共 7 条规则映射，耗时只按形态去重。最重的形态（308,467.548 ms）仅能确定无 WHERE，不能推断业务本来只需要部分行；两条星号查询缺真实列元数据，不建议盲目裁列。已确认诊断命中，但未凭措辞认定有候选或可节省时间。固定 118 条的前后对照：117 条状态与规则集合完全相同，1 条从评审异常恢复到有诊断（JOB 7a，无耗时），不计作新增在线改写。此批次没有证据支持按生产耗时启动下一项在线功能。
