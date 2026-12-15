# v0.4.0 业务 SQL 自动优化验收

范围：受限的 join3、self、outer、exists；不代表任意多表查询或相关子查询可自动执行。代码提交 `a648789997b9654d325195debf10a0e4f5cbbe94`，[GitHub Release](https://github.com/geekHypnos/mysql-plan-advisor/releases/tag/v0.4.0)。

- 验收 JAR SHA-256：`375d20f87da51321386e8025955750949607034885fa69f759c5777167782190`。仓库不含 JAR、数据库连接配置、私有 SQL 报告或原始数据库日志。
- [本轮脱敏证据](business.json) · [旧矩阵及 CLI 回归](regression.json) · [合成用例与预期](../../auto-optimize/business-v04.tsv) · [合成数据](../../auto-optimize/business-v04.sql)。
- Java 单元测试 1981 项，Python 38 + 84 项；外盘专用隔离引擎全量集成测试 18 套件 36 项，均无失败、错误或跳过。8.4.4 运行两个兼容性场景，复用打包命令与比较矩阵，不是每版各跑 36 项。
- 每版本 40 条合成输入，6 条正例、34 条拒绝。旧版以 join 或 semi 回放同一输入，均为 UNSUPPORTED_ONLINE_SHAPE。新版本每版新增可比 6 条，未失去可比项。三版合计 18 组正例在单条及批量两个入口均结果一致；102 个反例在批量入口保留排名并拒绝，另逐条单测核对两个入口均不发 JDBC。
- 36 次新形态独立决策：推荐 0，未达收益门槛 36。小表用于检验等价和错误拦截，不代表实际业务分布。syntheticCoverage 的秒数只是测试排名权重，不是执行耗时或生产节省。公开七天样本仍无授权实值及快照，实际节省未知。
- 结果按带类型、标签、NULL 及重复次数的多重集比较。实测来自同一只读一致性快照，预热 1 次后正式 8 对，使用语句级 ROWS_EXAMINED 与 TIMER_WAIT；至少胜 6 对、中位数降幅至少 10% 且至少 1 ms、检查行数不增。计划估算不作实际扫描数。两入口计时各自判定，JSON 分别保留路径、访问类型、中位数、胜次和原因。

## 新形态批量结果

|MySQL|用例|结果行|实际检查行中位数|服务端中位耗时 ms|胜次|判定|
|---|---|---:|---:|---:|---:|---|
|8.0.20|three|5|14.0 → 13.0|0.279860 → 0.283279|5/8|NO_GAIN|
|8.0.20|manager|2|6.0 → 7.0|0.284940 → 0.319088|3/8|NO_GAIN|
|8.0.20|left|6|10.0 → 8.0|0.293897 → 0.303569|2/8|NO_GAIN|
|8.0.20|right|6|10.0 → 8.0|0.436114 → 0.421273|5/8|NO_GAIN|
|8.0.20|correlated|4|12.0 → 9.0|1.284346 → 1.145049|5/8|NO_GAIN|
|8.0.20|duplicates|4|12.0 → 9.0|0.421035 → 0.485050|3/8|NO_GAIN|
|8.0.44|three|5|14.0 → 13.0|0.165202 → 0.160114|4/8|NO_GAIN|
|8.0.44|manager|2|6.0 → 7.0|0.201771 → 0.282143|1/8|NO_GAIN|
|8.0.44|left|6|10.0 → 8.0|0.274749 → 0.286652|1/8|NO_GAIN|
|8.0.44|right|6|10.0 → 8.0|0.194902 → 0.194173|2/8|NO_GAIN|
|8.0.44|correlated|4|12.0 → 9.0|0.151802 → 0.164957|2/8|NO_GAIN|
|8.0.44|duplicates|4|12.0 → 9.0|0.152386 → 0.145569|6/8|NO_GAIN|
|8.4.4|three|5|14.0 → 13.0|0.164501 → 0.194920|2/8|NO_GAIN|
|8.4.4|manager|2|6.0 → 7.0|0.141592 → 0.171149|3/8|NO_GAIN|
|8.4.4|left|6|10.0 → 8.0|0.142903 → 0.155580|3/8|NO_GAIN|
|8.4.4|right|6|10.0 → 8.0|0.128718 → 0.136973|3/8|NO_GAIN|
|8.4.4|correlated|4|12.0 → 9.0|0.193151 → 0.194949|5/8|NO_GAIN|
|8.4.4|duplicates|4|12.0 → 9.0|0.161942 → 0.158281|4/8|NO_GAIN|

三表连接保留重复行；自连接验证主管为空；左右连接均保留无匹配行；相关 EXISTS 对内键去重，不删除外层重复值。另验空内表、全 NULL、去掉 GROUP BY 后结果不等且无赢家、同名临时表遮蔽、RIGHT 保留侧异常日期、整数符号不一致。私有文件用后不纳入仓库。

## 原 23 例回归（分母独立）

|MySQL|完整计量|推荐数|DATE 实际检查行|DATE 服务端中位耗时 ms|判定|
|---|---:|---:|---:|---:|---|
|8.0.20|16/23|5|12000.0 → 2.0|1.534117 → 0.225156|RECOMMENDED|
|8.0.44|16/23|2|12000.0 → 2.0|0.999220 → 0.125366|NO_GAIN|
|8.4.4|16/23|2|12000.0 → 2.0|1.071811 → 0.112622|NO_GAIN|

## 复核

在项目根目录执行。依照[原验收说明](../../../../docs/operations-plan.md)配置外盘专用 Docker、临时数据目录和固定 SOAR 参照。另设 MPA_V03_JAR 为已归档的 v0.3.0 本地绝对路径；必须匹配 business.json 的 baselineSha256。缺少旧包时普通集成用例可以运行，但新验收汇总拒绝出具对照结论。

    ./mvnw -o package
    python3 -m unittest discover -s benchmarks/business-sql
    python3 -m unittest discover -s benchmarks/business-sql/parity
    ./mvnw -o -Pit test-compile failsafe:integration-test failsafe:verify
    python3 benchmarks/business-sql/operations/evidence.py
    python3 benchmarks/business-sql/auto-optimize/collect_business.py --runs target/business-v04 --output target/business-v04-summary.json

中间失败记录：同名临时表使用 LIKE 引用自身被 MySQL 拒绝，改为显式列定义；表达式连接键在分词阶段提前退出导致批量原因码不一致，已统一。首次全量回归受到同目录编译干扰，类加载失败；未沿用该轮证据。最终版在独立目录从完整源码重新打包、串行验收。回退只需撤销新形态选项或切回 v0.3.0，不涉及数据库迁移。
