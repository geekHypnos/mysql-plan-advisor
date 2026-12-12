# IN、子查询及 UNION 排序边界

固定 SOAR `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`，通过离线 workload 的 `--soar-rule-policy` 对照[103 条合成 SQL](../../parity/direct/membership-cases.txt)。两侧逐条比较**全部**诊断编号和等级，不只比较目标规则。

|版本|一致|有差异|无法比较|
|---|---:|---:|---:|
|[调整前](before.json)|68|35|0|
|[调整后](membership.json)|103|0|0|

[病例 63](../../parity/direct/membership-cases.txt#L63)的最后一个 UNION 分支使用 `WHERE id IN (NULL)`，而全局 ORDER BY 含一个 11 项 IN。固定 Vitess 只遍历 UNION 左右分支，Java 解析树却将全局排序表达式放到末分支下，原来后一个 IN 会覆盖前一个告警。现在将全局排序项按 AST 对象身份排除，保留 WHERE 的 ARG.004，定位到 `id IN (NULL)`。病例 64 将两个条件对调，保留 ARG.005。病例 66、67 的 ORDER BY 位于括号内的分支，仍须检查。普通审核不采用这条排除策略。

CLA.009 的固定回调检查排序文本和语句内投影别名，而非判断执行计划。病例 93、95 即使定义和使用分属不同查询块，固定策略仍记录两处位置，并明确不证明列归属。该信息不参与改写、索引绑定或 JDBC 准入。所有 predicateSpans 均基于原样本的 UTF-16 半开区间。

[回归摘要](regression.json)：8 组共 1,037 个输入，按组计数不跨组去重，另有 116 对隔离控制。Java 单测 1,895 项，Python 检查 99 项。固定回放原 349 条中 21 处非零位置对照未变。本构建未跑真库。

在 benchmarks/business-sql/parity 下复核，以 SOAR_ARCHIVE、MPA_SOAR_ORACLE、JAR 分别指定固定源码包、固定二进制和同一受测构建：

~~~sh
python3 audit_statement_diagnostics.py "$SOAR_ARCHIVE" "$MPA_SOAR_ORACLE" "$JAR" --corpus membership --require-match | diff - ../acceptance/2026-12-12-membership/membership.json
python3 -m unittest test_registry
~~~
