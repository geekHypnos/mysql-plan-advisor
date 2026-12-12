# 格式化、隐式列名和客户端终止符

固定 SOAR c12ae96ca63adac5eda38ca07b6d0fdf33a8552b，[输入](../../parity/direct/surface-cases.tsv)全部为公开合成 SQL。[改动前](before.json) 14/34，[改动后](after.json) 34/34；旧构建第 23、27、29、34 行重复运行会继续追加终止符，新构建重复运行均无新增候选。两次新构建回放输出逐字节一致。各版本 SHA-256 见报告头。

- 20 条 standard、10 条 delimiter、4 条先格式化再加终止符。单独 delimiter 比较完整文本（去掉 CLI 输出首尾空白），其余让固定版 standard 再格式化本地正文后比较，组合还须保留正确尾缀。不主张两种格式化器输出逐字相同。除已终止的第 22、29、30 行外，必须实际生成候选并命中每一步。另见 [23 条规则生命周期控制](lifecycle.json)。
- [MySQL 8.0.20](8.0.20-select-effects.json) 和 [8.0.44](8.0.44-select-effects.json) 的 formatLabels 记录 5 组只读查询。Java 候选与原文的列标签、类型、结果均一致。固定版在 21、25 改了列名，22 的内层 a+b 变成 a + b，外层引用旧名报 1054，Java 保留原名并返回 7 行；23、24 是显式别名及函数对照。
- 客户端终止符不送 JDBC。上述 34 条对照不能算作 34 条真库验证或加速结果。只有测试夹具执行选定的只读 SQL，生产入口只给文本预览。

在 parity 目录用固定版二进制与对应 JAR 复核：

    python3 check_surface.py "$MPA_SOAR_ORACLE" ../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar --java "$JAVA_HOME/bin/java" | diff - ../acceptance/2026-12-12-surface/after.json
    python3 -m unittest test_surface
