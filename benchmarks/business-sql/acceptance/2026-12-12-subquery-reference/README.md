# sub2join：固定回调与实际优化分开验证

固定 SOAR `c12ae96ca63adac5eda38ca07b6d0fdf33a8552b`，JAR SHA-256 `569b926baec89da00f484a8a55792d5f645fb1afd99b7a424b1c1b7f37e5c757`。本轮 1,899 项 Java 单测、102 项 Python 检查及双版本 VerifyReleaseIT 通过，未复跑同构建所有集成套件。

**原始回调对照。** 固定 CLI 关闭 DSN 时不提供实际列字典。这里用[直接回调](../../parity/direct/subquery_join.go)，仅提供 t1.id 和 t2.id 的内存字典。原有 3 个样本与新增 25 个[合成上下文](../../parity/direct/subquery-contexts.txt)共同核对。Java 的显式离线模式假设所引列存在，不查询数据库；[回放结果](references.json)有 26 个仅供对照的文本，2 个 EXISTS/NOT EXISTS 不改写，均经固定版 standard 规范化核对。位置相对原 SQL。普通模式仍需表结构证明。

**双版本结果。** [8.0.20](8.0.20.json)、[8.0.44](8.0.44.json) 的只读夹具中，t1.id 为 1、2、NULL，t2.id 为 1、1、NULL，另有空值列 title。测试在每个实例核对正常 workload analyze 和 SDK 的改写文本一致，再由夹具独立比较结果标签、类型、行多重集及指定排序。28 条正常改写均与原文结果一致。27 条仅走元数据回退，1 条走普通分析。不是耗时或扫描改善证明。

另由夹具独立读取摘要固定的 Go 文本，而不是直接执行用户的预览。每版 6 个与原文结果相同、12 个结果不同、6 个歧义列报 1052、4 个无效列报 1054。第 28 条中内层 OR 被直接追加在 AND 后，1 行变为 6 行。第 2 条 NOT IN 生成未引入内表的等号比较。这些差异不能算成等价优化。

从 benchmarks/business-sql/parity 运行：

~~~sh
python3 check_subquery_previews.py "$MPA_SOAR_ORACLE" "$JAR" | diff - ../acceptance/2026-12-12-subquery-reference/references.json
python3 -m unittest test_oracle_rewrites
~~~
