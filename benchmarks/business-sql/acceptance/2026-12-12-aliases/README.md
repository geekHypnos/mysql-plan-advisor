# 固定 SOAR 别名规则：52 个 SQL 的前后对照

对照提交 `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`。这是针对固定规则策略的无库测试，没有使用业务 SQL。两侧使用相同的[合成输入](../../parity/direct/alias-cases.txt)，以 SOAR 生成指纹，workload 读取带原文的 digest 并启用 `--soar-rule-policy`。逐条比较最终诊断编号集合及等级，不只检查 ALI.003。

|构建|一致|不一致|无法比较|
|---|---:|---:|---:|
|[修复前](before.json)|32|20|0|
|[修复后](aliases.json)|52|0|0|

- `SELECT col AS 'col' FROM tbl` 和 `UPDATE tbl AS tbl SET col=1 WHERE id=1` 都应提示同名别名。列名只比较最后一段，表名不带库名，区分大小写，保留引号内空格。计算表达式、派生表不是同名基础列或基础表。
- MySQL 的连续反引号可能是标识符内的转义。只在固定策略的离线诊断中保持原文等宽解析；不再报两个标识符紧邻。位置仍指向原始 SQL，aliasSpans 使用 UTF-16 半开区间。不作为列绑定、改写、在线执行的依据。
- [本构建回归](regression.json)：7 组共 934 个输入（按组计，不跨组去重），另核对 116 对隔离样本。原 349 行中 21 个非零上游位置的对照未变化。Java 单测 1,892 项。该构建未复跑真库；[前一构建真库验收](../2026-12-12-select-projections/README.md)不作为当前 JAR 的证明。

在 benchmarks/business-sql/parity 下，以同一 JAR 和固定 SOAR 复核：

~~~sh
python3 audit_statement_diagnostics.py "$SOAR_ARCHIVE" "$MPA_SOAR_ORACLE" "$JAR" --corpus aliases --require-match | diff - ../acceptance/2026-12-12-aliases/aliases.json
python3 -m unittest test_registry
~~~
